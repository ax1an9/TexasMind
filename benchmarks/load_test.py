"""Black-box HTTP REST + STOMP/WebSocket concurrency & load-testing runner for TexasMind."""

from __future__ import annotations

import argparse
import asyncio
from dataclasses import dataclass, field
from datetime import datetime, timezone
import json
import math
from pathlib import Path
import random
import statistics
import time
from typing import Any, Sequence
import uuid

import httpx

from stomp_client import AsyncStompClient, StompFrame, build_ws_url

SUPPORTED_BOT_TYPES = ("simple", "monte_carlo", "mcts", "mccfr", "react")


def percentile(sorted_values: Sequence[float], pct: float) -> float:
    """Compute a linear-interpolated percentile (0..100) from a pre-sorted sequence."""
    if not sorted_values:
        return 0.0
    if pct <= 0.0:
        return float(sorted_values[0])
    if pct >= 100.0:
        return float(sorted_values[-1])

    n = len(sorted_values)
    if n == 1:
        return float(sorted_values[0])

    rank = (pct / 100.0) * (n - 1)
    low = math.floor(rank)
    high = math.ceil(rank)
    if low == high:
        return float(sorted_values[low])
    weight = rank - low
    return float(sorted_values[low] + (sorted_values[high] - sorted_values[low]) * weight)


def summarize_latencies(values: Sequence[float]) -> dict[str, float | int]:
    """Compute count, min, mean, P50, P95, P99, and max latency in milliseconds."""
    if not values:
        return {
            "count": 0,
            "min_ms": 0.0,
            "mean_ms": 0.0,
            "p50_ms": 0.0,
            "p95_ms": 0.0,
            "p99_ms": 0.0,
            "max_ms": 0.0,
        }
    ordered = sorted(float(v) for v in values)
    return {
        "count": len(ordered),
        "min_ms": round(ordered[0], 2),
        "mean_ms": round(statistics.fmean(ordered), 2),
        "p50_ms": round(percentile(ordered, 50.0), 2),
        "p95_ms": round(percentile(ordered, 95.0), 2),
        "p99_ms": round(percentile(ordered, 99.0), 2),
        "max_ms": round(ordered[-1], 2),
    }


def choose_deterministic_action(
    game_state: dict[str, Any] | None,
    user_id: str,
    rng: random.Random,
    big_blind: int = 2,
) -> tuple[str, int]:
    """Choose a 100% legal, deterministic poker action from the latest GAME_STATE snapshot."""
    if not game_state:
        return ("CHECK", 0)

    current_bet = int(game_state.get("currentBet", 0))
    players = game_state.get("players") or []
    me = next((p for p in players if p.get("seatId") == user_id), None)
    if me is None:
        return ("CHECK", 0) if current_bet == 0 else ("CALL", 0)

    my_contrib = int(me.get("roundContribution", 0))
    my_chips = int(me.get("chips", 0))
    to_call = max(0, current_bet - my_contrib)

    roll = rng.random()
    if to_call == 0:
        if current_bet == 0 and my_chips >= big_blind and roll < 0.25:
            bet_amount = min(big_blind * 2, my_chips)
            return ("BET", bet_amount)
        return ("CHECK", 0)

    # Facing a bet: CALL is always legal in poker-core (capped at remaining chips as all-in).
    if roll < 0.20:
        return ("FOLD", 0)
    return ("CALL", 0)


@dataclass
class RoomMetrics:
    """Metrics collected by a single concurrent room worker."""

    room_idx: int
    completed: bool = False
    hands_completed: int = 0
    actions_completed: int = 0
    auth_latencies_ms: list[float] = field(default_factory=list)
    action_latencies_ms: list[float] = field(default_factory=list)
    error_count: int = 0
    timeout_count: int = 0
    errors: list[str] = field(default_factory=list)


@dataclass(frozen=True)
class BenchmarkConfig:
    """Configuration for a benchmark run."""

    base_url: str
    ws_path: str
    rooms: int
    bots_per_room: int
    bot_type: str
    hands: int
    seed: int
    label: str
    hand_timeout: float = 60.0
    action_timeout: float = 15.0
    ramp_up_ms: int = 0
    small_blind: int = 1
    big_blind: int = 2
    starting_chips: int = 200


async def run_room_worker(
    room_idx: int,
    run_id: str,
    cfg: BenchmarkConfig,
    http_client: httpx.AsyncClient,
) -> RoomMetrics:
    """Execute one full room lifecycle: auth -> connect -> create -> add bots -> play N hands -> cleanup."""
    metrics = RoomMetrics(room_idx=room_idx)
    rng = random.Random(cfg.seed + room_idx * 1009)
    nickname = f"b_{run_id}_{room_idx:03d}"
    token: str | None = None
    room_id: str | None = None
    stomp: AsyncStompClient | None = None

    if cfg.ramp_up_ms > 0 and room_idx > 0:
        await asyncio.sleep((cfg.ramp_up_ms * room_idx) / 1000.0)

    # Synchronization state driven by incoming STOMP frames.
    room_created_event = asyncio.Event()
    bots_ready_event = asyncio.Event()
    action_required_event = asyncio.Event()
    action_ack_event = asyncio.Event()
    hand_settled_event = asyncio.Event()
    fatal_error_event = asyncio.Event()

    expected_players = 1 + cfg.bots_per_room
    latest_game_state: dict[str, Any] | None = None
    pending_action_snapshot: tuple[int, str | None] | None = None
    fatal_error_msg: str | None = None

    def on_room_created(frame: StompFrame) -> None:
        nonlocal room_id
        data = frame.json() or {}
        if data.get("type") == "ROOM_CREATED" and data.get("roomId"):
            room_id = str(data["roomId"])
            room_created_event.set()

    def on_game_state(frame: StompFrame) -> None:
        nonlocal latest_game_state, pending_action_snapshot
        data = frame.json() or {}
        if data.get("type") != "GAME_STATE":
            return
        latest_game_state = data

        if pending_action_snapshot is not None:
            prev_len, prev_phase = pending_action_snapshot
            cur_len = len(data.get("actionHistory") or [])
            cur_phase = data.get("phase")
            cur_player = data.get("currentPlayerId")
            if cur_len > prev_len or cur_phase != prev_phase or cur_player != nickname:
                pending_action_snapshot = None
                action_ack_event.set()

    def on_action_required(frame: StompFrame) -> None:
        data = frame.json() or {}
        if data.get("type") == "ACTION_REQUIRED" and data.get("seatId") == nickname:
            action_required_event.set()

    def on_room_topic(frame: StompFrame) -> None:
        nonlocal pending_action_snapshot
        data = frame.json() or {}
        msg_type = data.get("type")
        if msg_type == "ROOM_STATE":
            players = data.get("players") or []
            if len(players) >= expected_players and data.get("canStart"):
                bots_ready_event.set()
        elif msg_type == "GAME_RESULT":
            if pending_action_snapshot is not None:
                pending_action_snapshot = None
                action_ack_event.set()
            hand_settled_event.set()

    def on_user_error(frame: StompFrame) -> None:
        nonlocal fatal_error_msg, pending_action_snapshot
        data = frame.json() or {}
        code = data.get("errorCode", "UNKNOWN")
        msg = data.get("message", frame.body)
        metrics.error_count += 1
        metrics.errors.append(f"room[{room_idx}] {code}: {msg}")
        if pending_action_snapshot is not None:
            pending_action_snapshot = None
            action_ack_event.set()
        if code in ("AGENT_UNAVAILABLE", "ROOM_NOT_FOUND"):
            fatal_error_msg = f"{code}: {msg}"
            fatal_error_event.set()

    def on_stomp_error(frame: StompFrame) -> None:
        nonlocal fatal_error_msg
        msg = frame.headers.get("message", frame.body)
        metrics.error_count += 1
        metrics.errors.append(f"room[{room_idx}] STOMP_ERROR: {msg}")
        fatal_error_msg = f"STOMP_ERROR: {msg}"
        fatal_error_event.set()

    try:
        # 1. REST login
        t_auth_start = time.perf_counter()
        resp = await http_client.post(
            f"{cfg.base_url.rstrip('/')}/api/auth/login",
            json={"nickname": nickname},
        )
        auth_ms = (time.perf_counter() - t_auth_start) * 1000.0
        if resp.status_code != 200:
            metrics.error_count += 1
            metrics.errors.append(f"room[{room_idx}] login HTTP {resp.status_code}: {resp.text}")
            return metrics
        metrics.auth_latencies_ms.append(auth_ms)
        login_data = resp.json()
        token = login_data["token"]

        # 2. STOMP over WebSocket connect
        ws_url = build_ws_url(cfg.base_url, cfg.ws_path)
        stomp = AsyncStompClient(ws_url, token=token, connect_timeout=cfg.action_timeout)
        stomp.set_error_handler(on_stomp_error)
        await stomp.connect()

        # 3. Subscribe to user private queues and allow broker registration to settle
        await stomp.subscribe("/user/queue/room-created", on_room_created)
        await stomp.subscribe("/user/queue/game-state", on_game_state)
        await stomp.subscribe("/user/queue/action-required", on_action_required)
        await stomp.subscribe("/user/queue/error", on_user_error)
        await asyncio.sleep(0.05)

        # 4. Create room
        await stomp.send(
            "/app/room/create",
            {
                "roomName": f"bench-{run_id}-{room_idx}",
                "maxPlayers": max(2, expected_players),
                "smallBlind": cfg.small_blind,
                "bigBlind": cfg.big_blind,
                "startingChips": cfg.starting_chips,
            },
        )
        try:
            await asyncio.wait_for(room_created_event.wait(), timeout=cfg.action_timeout)
        except TimeoutError:
            metrics.timeout_count += 1
            metrics.errors.append(f"room[{room_idx}] timed out waiting for room-created")
            return metrics
        assert room_id is not None

        # 5. Subscribe to room topic and add bots
        await stomp.subscribe(f"/topic/room/{room_id}", on_room_topic)
        await asyncio.sleep(0.05)
        for _ in range(cfg.bots_per_room):
            await stomp.send(
                "/app/room/add-bot",
                {"roomId": room_id, "agentType": cfg.bot_type},
            )

        wait_ready = asyncio.create_task(bots_ready_event.wait())
        wait_fatal = asyncio.create_task(fatal_error_event.wait())
        done, pending = await asyncio.wait(
            {wait_ready, wait_fatal},
            timeout=cfg.action_timeout,
            return_when=asyncio.FIRST_COMPLETED,
        )
        for task in pending:
            task.cancel()
        if fatal_error_event.is_set():
            return metrics
        if not bots_ready_event.is_set():
            metrics.timeout_count += 1
            metrics.errors.append(f"room[{room_idx}] timed out waiting for bots to join")
            return metrics

        # 6. Play configured number of hands
        for hand_idx in range(1, cfg.hands + 1):
            hand_settled_event.clear()
            action_required_event.clear()
            action_ack_event.clear()
            pending_action_snapshot = None

            await stomp.send("/app/room/start", {"roomId": room_id})

            hand_deadline = asyncio.get_running_loop().time() + cfg.hand_timeout
            while not hand_settled_event.is_set():
                if fatal_error_event.is_set():
                    return metrics

                remaining = hand_deadline - asyncio.get_running_loop().time()
                if remaining <= 0:
                    metrics.timeout_count += 1
                    metrics.errors.append(
                        f"room[{room_idx}] hand {hand_idx} timed out after {cfg.hand_timeout}s"
                    )
                    return metrics

                t_action = asyncio.create_task(action_required_event.wait())
                t_settled = asyncio.create_task(hand_settled_event.wait())
                t_fatal = asyncio.create_task(fatal_error_event.wait())
                _, pending_tasks = await asyncio.wait(
                    {t_action, t_settled, t_fatal},
                    timeout=remaining,
                    return_when=asyncio.FIRST_COMPLETED,
                )
                for task in pending_tasks:
                    task.cancel()

                if fatal_error_event.is_set():
                    return metrics
                if hand_settled_event.is_set():
                    break

                if action_required_event.is_set():
                    action_required_event.clear()
                    action_type, amount = choose_deterministic_action(
                        latest_game_state, nickname, rng, big_blind=cfg.big_blind
                    )
                    prev_len = len((latest_game_state or {}).get("actionHistory") or [])
                    prev_phase = (latest_game_state or {}).get("phase")
                    pending_action_snapshot = (prev_len, prev_phase)
                    action_ack_event.clear()

                    t_act_start = time.perf_counter()
                    await stomp.send(
                        "/app/game/action",
                        {
                            "roomId": room_id,
                            "action": action_type,
                            "amount": amount,
                        },
                    )
                    try:
                        await asyncio.wait_for(action_ack_event.wait(), timeout=cfg.action_timeout)
                        act_ms = (time.perf_counter() - t_act_start) * 1000.0
                        metrics.action_latencies_ms.append(act_ms)
                        metrics.actions_completed += 1
                    except TimeoutError:
                        pending_action_snapshot = None
                        metrics.timeout_count += 1
                        metrics.errors.append(
                            f"room[{room_idx}] hand {hand_idx} action {action_type} timed out"
                        )
                        return metrics

            metrics.hands_completed += 1

        metrics.completed = True
        return metrics

    except TimeoutError as exc:
        metrics.timeout_count += 1
        metrics.errors.append(f"room[{room_idx}] timeout: {exc}")
        return metrics
    except Exception as exc:
        metrics.error_count += 1
        metrics.errors.append(f"room[{room_idx}] exception: {type(exc).__name__}: {exc}")
        return metrics
    finally:
        if stomp is not None:
            if room_id is not None:
                try:
                    await stomp.send("/app/room/leave", {"roomId": room_id})
                except Exception:
                    pass
            try:
                await stomp.disconnect()
            except Exception:
                pass
        if token is not None:
            try:
                await http_client.post(
                    f"{cfg.base_url.rstrip('/')}/api/auth/logout",
                    headers={"Authorization": f"Bearer {token}"},
                )
            except Exception:
                pass


def build_report(
    cfg: BenchmarkConfig,
    room_metrics: Sequence[RoomMetrics],
    duration_sec: float,
) -> dict[str, Any]:
    """Aggregate per-room metrics into a JSON-serializable benchmark report."""
    rooms_completed = sum(1 for m in room_metrics if m.completed)
    hands_completed = sum(m.hands_completed for m in room_metrics)
    actions_completed = sum(m.actions_completed for m in room_metrics)
    error_count = sum(m.error_count for m in room_metrics)
    timeout_count = sum(m.timeout_count for m in room_metrics)

    auth_latencies = [v for m in room_metrics for v in m.auth_latencies_ms]
    action_latencies = [v for m in room_metrics for v in m.action_latencies_ms]
    all_errors = [err for m in room_metrics for err in m.errors]

    safe_duration = max(duration_sec, 1e-6)
    return {
        "label": cfg.label,
        "timestamp_utc": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "config": {
            "base_url": cfg.base_url,
            "ws_path": cfg.ws_path,
            "rooms": cfg.rooms,
            "bots_per_room": cfg.bots_per_room,
            "bot_type": cfg.bot_type,
            "hands_per_room": cfg.hands,
            "seed": cfg.seed,
        },
        "summary": {
            "duration_sec": round(duration_sec, 3),
            "rooms_requested": cfg.rooms,
            "rooms_completed": rooms_completed,
            "hands_requested": cfg.rooms * cfg.hands,
            "hands_completed": hands_completed,
            "actions_completed": actions_completed,
            "hands_per_sec": round(hands_completed / safe_duration, 3),
            "actions_per_sec": round(actions_completed / safe_duration, 3),
            "error_count": error_count,
            "timeout_count": timeout_count,
        },
        "latency": {
            "auth_ms": summarize_latencies(auth_latencies),
            "action_rtt_ms": summarize_latencies(action_latencies),
        },
        "errors": all_errors[:50],
    }


async def run_benchmark(cfg: BenchmarkConfig) -> dict[str, Any]:
    """Run all concurrent rooms and return the aggregated benchmark report."""
    run_id = uuid.uuid4().hex[:4]
    limits = httpx.Limits(
        max_connections=max(20, cfg.rooms * 2),
        max_keepalive_connections=max(20, cfg.rooms),
    )
    timeout = httpx.Timeout(cfg.action_timeout)

    t0 = time.perf_counter()
    async with httpx.AsyncClient(limits=limits, timeout=timeout) as http_client:
        tasks = [
            asyncio.create_task(run_room_worker(i, run_id, cfg, http_client))
            for i in range(cfg.rooms)
        ]
        results = await asyncio.gather(*tasks)
    duration_sec = time.perf_counter() - t0
    return build_report(cfg, results, duration_sec)


def print_summary(report: dict[str, Any]) -> None:
    """Print a concise human-readable benchmark summary to stdout."""
    s = report["summary"]
    act = report["latency"]["action_rtt_ms"]
    auth = report["latency"]["auth_ms"]
    cfg = report["config"]

    print(f"=== TexasMind Benchmark: {report['label']} ===")
    print(
        f"Target: {cfg['base_url']} | Rooms: {cfg['rooms']} | "
        f"Bots/room: {cfg['bots_per_room']} ({cfg['bot_type']}) | "
        f"Hands/room: {cfg['hands_per_room']} | Seed: {cfg['seed']}"
    )
    print(
        f"Completed: {s['rooms_completed']}/{s['rooms_requested']} rooms, "
        f"{s['hands_completed']}/{s['hands_requested']} hands, "
        f"{s['actions_completed']} actions in {s['duration_sec']:.2f}s"
    )
    print(
        f"Throughput: {s['hands_per_sec']:.2f} hands/s | {s['actions_per_sec']:.2f} actions/s"
    )
    print(
        f"Action RTT (ms): P50={act['p50_ms']:.2f} | P95={act['p95_ms']:.2f} | "
        f"P99={act['p99_ms']:.2f} | Max={act['max_ms']:.2f} (n={act['count']})"
    )
    print(
        f"Auth Latency (ms): P50={auth['p50_ms']:.2f} | P95={auth['p95_ms']:.2f} | "
        f"Max={auth['max_ms']:.2f} (n={auth['count']})"
    )
    print(f"Errors: {s['error_count']} | Timeouts: {s['timeout_count']}")
    if report["errors"]:
        print("Sample errors:")
        for err in report["errors"][:5]:
            print(f"  - {err}")


def parse_args(argv: Sequence[str] | None = None) -> argparse.Namespace:
    """Parse CLI arguments."""
    parser = argparse.ArgumentParser(
        description="TexasMind cross-version HTTP + STOMP/WebSocket concurrency load tester"
    )
    parser.add_argument(
        "--base-url",
        default="http://localhost:8080",
        help="Base HTTP(S) URL of poker-server (default: http://localhost:8080)",
    )
    parser.add_argument(
        "--ws-path",
        default="/ws/poker/websocket",
        help="Raw WebSocket STOMP endpoint path (default: /ws/poker/websocket)",
    )
    parser.add_argument(
        "--rooms",
        type=int,
        default=10,
        help="Number of concurrent rooms to run (default: 10)",
    )
    parser.add_argument(
        "--bots-per-room",
        type=int,
        default=2,
        help="Number of AI bots per room (default: 2)",
    )
    parser.add_argument(
        "--bot-type",
        choices=SUPPORTED_BOT_TYPES,
        default="simple",
        help="AI bot type to add to each room (default: simple)",
    )
    parser.add_argument(
        "--hands",
        type=int,
        default=5,
        help="Number of hands to play per room (default: 5)",
    )
    parser.add_argument(
        "--seed",
        type=int,
        default=42,
        help="Deterministic seed for simulated human player decisions (default: 42)",
    )
    parser.add_argument(
        "--label",
        default="unnamed",
        help="Run label stored in the JSON report (e.g., jdk8-sb27-platform)",
    )
    parser.add_argument(
        "--output",
        type=Path,
        default=None,
        help="Optional path to write the JSON benchmark report",
    )
    parser.add_argument(
        "--hand-timeout",
        type=float,
        default=60.0,
        help="Per-hand timeout in seconds (default: 60.0)",
    )
    parser.add_argument(
        "--action-timeout",
        type=float,
        default=15.0,
        help="Per-action / setup timeout in seconds (default: 15.0)",
    )
    parser.add_argument(
        "--ramp-up-ms",
        type=int,
        default=0,
        help="Optional stagger delay in ms between starting consecutive rooms (default: 0)",
    )
    return parser.parse_args(argv)


def main(argv: Sequence[str] | None = None) -> int:
    """CLI entrypoint."""
    args = parse_args(argv)
    if args.rooms < 1:
        raise SystemExit("--rooms must be >= 1")
    if args.bots_per_room < 1:
        raise SystemExit("--bots-per-room must be >= 1")
    if args.hands < 1:
        raise SystemExit("--hands must be >= 1")

    cfg = BenchmarkConfig(
        base_url=args.base_url,
        ws_path=args.ws_path,
        rooms=args.rooms,
        bots_per_room=args.bots_per_room,
        bot_type=args.bot_type,
        hands=args.hands,
        seed=args.seed,
        label=args.label,
        hand_timeout=args.hand_timeout,
        action_timeout=args.action_timeout,
        ramp_up_ms=args.ramp_up_ms,
    )

    report = asyncio.run(run_benchmark(cfg))
    print_summary(report)

    if args.output is not None:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        print(f"Report written to {args.output}")

    s = report["summary"]
    return 0 if (s["error_count"] == 0 and s["timeout_count"] == 0) else 1


if __name__ == "__main__":
    raise SystemExit(main())
