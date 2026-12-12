# TexasMind Concurrency & Load-Testing Benchmark Suite

A black-box HTTP REST + STOMP 1.2 / WebSocket load-testing suite designed to benchmark **any** version of `poker-server` (e.g. JDK 8 + Spring Boot 2.7 `main`, JDK 21 + Spring Boot 3.4 + Virtual Threads, or future Actor branches) using the exact same protocol and deterministic workload.

## Protocol Flow

Each concurrent room worker executes the real client lifecycle against `poker-server`:

1. `POST /api/auth/login` with a unique benchmark nickname (`<= 24` chars) to obtain a session `token` (records `auth_ms`).
2. Opens a raw WebSocket connection to `/ws/poker/websocket` (Spring SockJS raw WebSocket transport) and performs STOMP 1.2 `CONNECT` with header `token: <token>`.
3. Subscribes to `/user/queue/room-created`, `/user/queue/game-state`, `/user/queue/action-required`, and `/user/queue/error`.
4. Sends `/app/room/create`, waits for `ROOM_CREATED`, subscribes to `/topic/room/{roomId}`, and adds `--bots-per-room` bots via `/app/room/add-bot`.
5. Plays `--hands` consecutive hands via `/app/room/start`:
   - Responds to each `ACTION_REQUIRED` with a deterministic, seed-controlled legal action (`/app/game/action`) and measures round-trip latency until the server broadcasts the resulting `GAME_STATE` or `GAME_RESULT` (`action_rtt_ms`).
   - Waits for `GAME_RESULT` before starting the next hand.
6. Cleans up with `/app/room/leave`, STOMP `DISCONNECT`, and `POST /api/auth/logout`.

## Setup

Requires Python 3.11+ and [`uv`](https://docs.astral.sh/uv/):

```bash
cd benchmarks
uv sync --extra dev
```

Run the unit test suite (no live server required):

```bash
cd benchmarks
uv run pytest -v
```

## Comparing `main` (JDK 8) vs `feat/jdk21-spring-boot-3` (JDK 21)

### 1. Benchmark `main` (JDK 8 + Spring Boot 2.7 + Platform Threads)

Start `poker-server` on `main` (e.g. `http://localhost:8080`), then run:

```bash
cd benchmarks
uv run python load_test.py \
  --base-url http://localhost:8080 \
  --rooms 20 \
  --bots-per-room 2 \
  --bot-type simple \
  --hands 5 \
  --seed 42 \
  --label jdk8-sb27-platform \
  --output results/jdk8-sb27.json
```

### 2. Benchmark `feat/jdk21-spring-boot-3` (JDK 21 + Spring Boot 3.4 + Virtual Threads)

Stop the JDK 8 server, start `poker-server` from `feat/jdk21-spring-boot-3` on `http://localhost:8080`, and run the exact same command with a new label and output path:

```bash
cd benchmarks
uv run python load_test.py \
  --base-url http://localhost:8080 \
  --rooms 20 \
  --bots-per-room 2 \
  --bot-type simple \
  --hands 5 \
  --seed 42 \
  --label jdk21-sb34-vthreads \
  --output results/jdk21-sb34.json
```

### 3. Generate Markdown Comparison Table

```bash
cd benchmarks
uv run python compare_reports.py \
  results/jdk8-sb27.json \
  results/jdk21-sb34.json \
  --title "JDK 8 (Platform Threads) vs JDK 21 (Virtual Threads)"
```

Optionally save the Markdown table directly to a file with `--output results/comparison.md`. You can pass 3 or more JSON reports to compare additional branches (e.g. an Actor concurrency branch) side-by-side against the first report as baseline.

## CLI Reference

### `load_test.py`

| Option | Default | Description |
| --- | --- | --- |
| `--base-url` | `http://localhost:8080` | Base HTTP(S) URL of `poker-server` |
| `--ws-path` | `/ws/poker/websocket` | Raw WebSocket STOMP endpoint path |
| `--rooms` | `10` | Number of concurrent rooms |
| `--bots-per-room` | `2` | Number of AI bots per room |
| `--bot-type` | `simple` | Bot type: `simple`, `monte_carlo`, `mcts`, `mccfr`, `react` |
| `--hands` | `5` | Number of hands per room |
| `--seed` | `42` | Deterministic seed for simulated human actions |
| `--label` | `unnamed` | Label recorded in the JSON report |
| `--output` | *(none)* | Output path for JSON report |
| `--hand-timeout` | `60.0` | Per-hand timeout in seconds |
| `--action-timeout` | `15.0` | Per-action / setup timeout in seconds |
| `--ramp-up-ms` | `0` | Optional stagger delay (ms) between room starts |

### `compare_reports.py`

```bash
uv run python compare_reports.py <baseline.json> <candidate1.json> [<candidate2.json> ...] [--title "..."] [--output out.md]
```
