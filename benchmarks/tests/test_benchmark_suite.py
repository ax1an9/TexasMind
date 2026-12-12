"""Unit tests for the TexasMind benchmark suite (no live server required)."""

from __future__ import annotations

import json
from pathlib import Path
import random

import pytest

from compare_reports import main as compare_main
from compare_reports import render_comparison_markdown
from load_test import (
    BenchmarkConfig,
    RoomMetrics,
    build_report,
    choose_deterministic_action,
    percentile,
    summarize_latencies,
)
from stomp_client import (
    StompError,
    StompFrame,
    build_ws_url,
    decode_frame,
    encode_frame,
    encode_heartbeat,
    escape_header_value,
    unescape_header_value,
)


# ---------------------------------------------------------------------------
# STOMP 1.2 frame encoding / decoding tests
# ---------------------------------------------------------------------------


def test_stomp_connect_encode_decode_roundtrip() -> None:
    frame = StompFrame(
        command="CONNECT",
        headers={
            "accept-version": "1.2",
            "host": "localhost",
            "heart-beat": "10000,10000",
            "token": "abc:123\\raw",
        },
    )
    wire = encode_frame(frame)
    assert wire.endswith("\x00")
    assert "token:abc:123\\raw\n" in wire  # CONNECT headers are NOT escaped per STOMP 1.2

    decoded = decode_frame(wire)
    assert decoded is not None
    assert decoded.command == "CONNECT"
    assert decoded.headers["accept-version"] == "1.2"
    assert decoded.headers["token"] == "abc:123\\raw"
    assert decoded.body == ""


def test_stomp_send_message_json_body_and_escaping() -> None:
    body = json.dumps({"roomId": "room_1", "action": "CALL", "amount": 0})
    frame = StompFrame(
        command="SEND",
        headers={
            "destination": "/app/game/action",
            "content-type": "application/json",
            "x-custom": "a:b\\c\nd",
            "content-length": str(len(body.encode("utf-8"))),
        },
        body=body,
    )
    wire = encode_frame(frame)
    assert "x-custom:a\\cb\\\\c\\nd\n" in wire

    decoded = decode_frame(wire)
    assert decoded is not None
    assert decoded.command == "SEND"
    assert decoded.headers["destination"] == "/app/game/action"
    assert decoded.headers["x-custom"] == "a:b\\c\nd"
    assert decoded.json() == {"roomId": "room_1", "action": "CALL", "amount": 0}


def test_stomp_decode_crlf_and_heartbeat() -> None:
    assert decode_frame(encode_heartbeat()) is None
    assert decode_frame("\r\n") is None
    assert decode_frame(b"\n\n") is None

    raw = (
        "MESSAGE\r\n"
        "subscription:sub-1\r\n"
        "destination:/user/queue/game-state\r\n"
        "content-type:application/json\r\n"
        "\r\n"
        '{"type":"GAME_STATE","phase":"FLOP"}\x00\n'
    )
    decoded = decode_frame(raw)
    assert decoded is not None
    assert decoded.command == "MESSAGE"
    assert decoded.headers["subscription"] == "sub-1"
    assert decoded.json() == {"type": "GAME_STATE", "phase": "FLOP"}


def test_stomp_decode_first_header_wins_and_malformed_raises() -> None:
    raw = "MESSAGE\nfoo:first\nfoo:second\n\nhello\x00"
    decoded = decode_frame(raw)
    assert decoded is not None
    assert decoded.headers["foo"] == "first"

    with pytest.raises(StompError):
        decode_frame("MESSAGE\nno-terminator-here")


def test_header_escape_unescape_roundtrip() -> None:
    original = "val:with\\slashes\rand\nlines"
    escaped = escape_header_value(original)
    assert ":" not in escaped
    assert "\r" not in escaped
    assert "\n" not in escaped
    assert unescape_header_value(escaped) == original


def test_build_ws_url() -> None:
    assert build_ws_url("http://localhost:8080") == "ws://localhost:8080/ws/poker/websocket"
    assert build_ws_url("http://localhost:8080/") == "ws://localhost:8080/ws/poker/websocket"
    assert build_ws_url("https://poker.example.com/api", "/ws/poker/websocket") == (
        "wss://poker.example.com/api/ws/poker/websocket"
    )
    with pytest.raises(ValueError):
        build_ws_url("ftp://localhost:8080")


# ---------------------------------------------------------------------------
# Latency percentile & summary tests
# ---------------------------------------------------------------------------


def test_percentile_edge_cases_and_interpolation() -> None:
    assert percentile([], 50.0) == 0.0
    assert percentile([12.5], 95.0) == 12.5

    vals = [10.0, 20.0, 30.0, 40.0, 50.0]
    assert percentile(vals, 0.0) == 10.0
    assert percentile(vals, 50.0) == 30.0
    assert percentile(vals, 100.0) == 50.0
    assert percentile(vals, 25.0) == pytest.approx(20.0)
    assert percentile(vals, 75.0) == pytest.approx(40.0)


def test_summarize_latencies() -> None:
    empty = summarize_latencies([])
    assert empty["count"] == 0
    assert empty["p99_ms"] == 0.0

    # Unsorted 1..100
    samples = [float(i) for i in reversed(range(1, 101))]
    summary = summarize_latencies(samples)
    assert summary["count"] == 100
    assert summary["min_ms"] == 1.0
    assert summary["max_ms"] == 100.0
    assert summary["mean_ms"] == 50.5
    assert summary["p50_ms"] == 50.5
    assert summary["p95_ms"] == 95.05
    assert summary["p99_ms"] == 99.01


# ---------------------------------------------------------------------------
# Deterministic action policy & report aggregation tests
# ---------------------------------------------------------------------------


def test_choose_deterministic_action_legality_and_reproducibility() -> None:
    state_no_bet = {
        "currentBet": 0,
        "players": [
            {"seatId": "p1", "chips": 200, "roundContribution": 0},
            {"seatId": "Bot_1", "chips": 200, "roundContribution": 0},
        ],
    }
    rng1 = random.Random(42)
    rng2 = random.Random(42)
    seq1 = [choose_deterministic_action(state_no_bet, "p1", rng1, big_blind=2) for _ in range(30)]
    seq2 = [choose_deterministic_action(state_no_bet, "p1", rng2, big_blind=2) for _ in range(30)]
    assert seq1 == seq2
    for action, amount in seq1:
        assert action in ("CHECK", "BET")
        if action == "BET":
            assert amount >= 2

    state_facing_bet = {
        "currentBet": 10,
        "players": [
            {"seatId": "p1", "chips": 190, "roundContribution": 2},
            {"seatId": "Bot_1", "chips": 190, "roundContribution": 10},
        ],
    }
    rng3 = random.Random(99)
    for _ in range(30):
        action, amount = choose_deterministic_action(state_facing_bet, "p1", rng3, big_blind=2)
        assert action in ("FOLD", "CALL")
        assert amount == 0


def test_build_report_aggregation() -> None:
    cfg = BenchmarkConfig(
        base_url="http://localhost:8080",
        ws_path="/ws/poker/websocket",
        rooms=2,
        bots_per_room=2,
        bot_type="simple",
        hands=5,
        seed=42,
        label="test-run",
    )
    m0 = RoomMetrics(
        room_idx=0,
        completed=True,
        hands_completed=5,
        actions_completed=12,
        auth_latencies_ms=[5.0],
        action_latencies_ms=[2.0, 4.0, 6.0],
    )
    m1 = RoomMetrics(
        room_idx=1,
        completed=True,
        hands_completed=5,
        actions_completed=8,
        auth_latencies_ms=[7.0],
        action_latencies_ms=[8.0, 10.0],
    )
    report = build_report(cfg, [m0, m1], duration_sec=4.0)
    assert report["label"] == "test-run"
    assert report["summary"]["rooms_completed"] == 2
    assert report["summary"]["hands_completed"] == 10
    assert report["summary"]["actions_completed"] == 20
    assert report["summary"]["hands_per_sec"] == 2.5
    assert report["summary"]["actions_per_sec"] == 5.0
    assert report["latency"]["action_rtt_ms"]["p50_ms"] == 6.0
    assert report["latency"]["auth_ms"]["mean_ms"] == 6.0


# ---------------------------------------------------------------------------
# Markdown comparison report tests
# ---------------------------------------------------------------------------


def _sample_report(
    label: str,
    *,
    duration: float,
    hands_per_sec: float,
    actions_per_sec: float,
    p50: float,
    p95: float,
    p99: float,
    max_ms: float,
    rooms: int = 10,
) -> dict:
    return {
        "label": label,
        "timestamp_utc": "2026-12-12T09:00:00Z",
        "config": {
            "base_url": "http://localhost:8080",
            "ws_path": "/ws/poker/websocket",
            "rooms": rooms,
            "bots_per_room": 2,
            "bot_type": "simple",
            "hands_per_room": 5,
            "seed": 42,
        },
        "summary": {
            "duration_sec": duration,
            "rooms_requested": rooms,
            "rooms_completed": rooms,
            "hands_requested": rooms * 5,
            "hands_completed": rooms * 5,
            "actions_completed": 120,
            "hands_per_sec": hands_per_sec,
            "actions_per_sec": actions_per_sec,
            "error_count": 0,
            "timeout_count": 0,
        },
        "latency": {
            "auth_ms": {"count": rooms, "p50_ms": 4.0, "p95_ms": 8.0, "p99_ms": 9.0, "max_ms": 10.0},
            "action_rtt_ms": {
                "count": 120,
                "p50_ms": p50,
                "p95_ms": p95,
                "p99_ms": p99,
                "max_ms": max_ms,
            },
        },
        "errors": [],
    }


def test_render_comparison_markdown_with_deltas() -> None:
    r1 = _sample_report(
        "jdk8-sb27-platform",
        duration=20.0,
        hands_per_sec=2.5,
        actions_per_sec=6.0,
        p50=10.0,
        p95=25.0,
        p99=40.0,
        max_ms=60.0,
    )
    r2 = _sample_report(
        "jdk21-sb34-vthreads",
        duration=16.0,
        hands_per_sec=3.125,
        actions_per_sec=7.5,
        p50=8.0,
        p95=18.0,
        p99=28.0,
        max_ms=42.0,
    )

    md = render_comparison_markdown([r1, r2], title="JDK 8 vs JDK 21")
    assert "## JDK 8 vs JDK 21" in md
    assert "**Workload:** 10 rooms, 2 `simple` bots/room, 5 hands/room, seed=42" in md
    assert "| Metric | jdk8-sb27-platform (baseline) | jdk21-sb34-vthreads |" in md
    assert "| Throughput (hands/s) | 2.50 | 3.12 (+25.0%) |" in md or "| Throughput (hands/s) | 2.50 | 3.13 (+25.0%) |" in md
    assert "| Action RTT P50 (ms) | 10.00 | 8.00 (-20.0%) |" in md
    assert "| Errors | 0 | 0 |" in md


def test_render_comparison_markdown_config_mismatch_and_cli(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    r1 = _sample_report(
        "run-a",
        duration=10.0,
        hands_per_sec=5.0,
        actions_per_sec=10.0,
        p50=5.0,
        p95=10.0,
        p99=15.0,
        max_ms=20.0,
        rooms=10,
    )
    r2 = _sample_report(
        "run-b",
        duration=10.0,
        hands_per_sec=10.0,
        actions_per_sec=20.0,
        p50=4.0,
        p95=8.0,
        p99=12.0,
        max_ms=16.0,
        rooms=20,
    )

    p1 = tmp_path / "r1.json"
    p2 = tmp_path / "r2.json"
    out = tmp_path / "comparison.md"
    p1.write_text(json.dumps(r1), encoding="utf-8")
    p2.write_text(json.dumps(r2), encoding="utf-8")

    exit_code = compare_main([str(p1), str(p2), "--output", str(out)])
    assert exit_code == 0

    stdout = capsys.readouterr().out
    assert "different workload configurations" in stdout
    assert out.read_text(encoding="utf-8") == stdout

    with pytest.raises(ValueError):
        render_comparison_markdown([r1])
