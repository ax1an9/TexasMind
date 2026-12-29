# Texas Hold'em Poker

[![CI](https://github.com/ax1an9/TexasMind/actions/workflows/ci.yml/badge.svg)](https://github.com/ax1an9/TexasMind/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)
![Python](https://img.shields.io/badge/Python-3.11%2B-3776AB?logo=python&logoColor=white)
![React](https://img.shields.io/badge/React-19-20232A?logo=react&logoColor=61DAFB)
[![License](https://img.shields.io/badge/License-MIT-2ebd85)](./LICENSE)

[中文](./README_CN.md)

A multiplayer Texas Hold'em poker game with an AI-powered opponent system. Features a Java Spring Boot backend, a LangChain ReAct AI agent in Python, a React frontend, and MongoDB for player profile persistence.

## Architecture

```mermaid
flowchart LR
  Frontend["Frontend\nReact/Vite"]
  Backend["Java Backend\nSpring Boot\nport 8080"]
  Agent["Python AI Agent\nLangChain ReAct\nport 9090"]
  Frontend -- "STOMP/WebSocket (port 8080)" --> Backend
  Backend -- "gRPC (port 9090)" --> Agent
```

**Three-tier architecture:**

- **Frontend** -- React 19 + Vite, 100vh zero-scroll widescreen 3-zone cockpit table, communicates via STOMP over WebSocket (SockJS) and REST APIs
- **Backend** -- Spring Boot 3.4 + MongoDB + file-backed replay volume, manages rooms, lightweight token auth, game flow, rules enforcement, player profiles, and hand replays
- **AI Agent** -- Python 3.11+, stateless LangChain ReAct agent (ADR-002) with explicit Pydantic `args_schema` poker tools and bounded-timeout heuristic fallback

## Key Features

### Lightweight Session-Token Authentication & Reconnection Recovery

Issues opaque session tokens via `POST /api/auth/login`, `GET /api/auth/me`, and `POST /api/auth/logout`, securing both STOMP WebSocket handshakes and REST APIs (`/api/replays/*`):
- **5s STOMP Bidirectional Heartbeat & 120s Grace Period**: Detects silent disconnects (network drop / Wi-Fi loss) deterministically, preserves the player's seat and chips for 120s (keeping solo-human + Bot rooms alive), and restores room state seamlessly on browser refresh or reconnect via `/app/room/resume`;
- **Unified 30s → 10s Turn Timeout & Strict Time Budget**: First turn after disconnect keeps 30s, then shortens to 10s (same for online AFK timeouts) and restores to 30s after a manual valid action; reconnecting or sending an invalid action never resets or extends the turn deadline;
- **Sit-Out, Host Handover & Multi-Tab Takeover**: Disconnected players automatically sit out without blocking the next hand, multi-human rooms immediately transfer host on host disconnect, opening a second tab with the same token sends `SESSION_REPLACED` to the old tab, and nicknames in grace period are protected from hijacking (`409 Conflict`).

### Game Modes (Tournament / Classic), Zero-Sum Ledger & Core Fairness Rules

Room rules are decoupled from `GameRoom` via `RoomModePolicy`:
- **Tournament Elimination (`TOURNAMENT`, default)**: Busted players (`chips == 0`) are eliminated into hidden-card spectator view while remaining players continue until a single champion emerges with full `#1 / #2 / ...` rankings;
- **Classic Mode (`CLASSIC`)**: Ends the session as soon as any seated player busts;
- **Zero-Sum Chip Ledger (`RoomChipLedger`)**: Retains departed and expired players in the final `SessionSummary` so total net chip changes across the table strictly sum to `0`;
- **WSOP Core Fairness Rules (`poker-core`)**: Enforces incomplete all-in raise-reopening restrictions (preventing already-acted players from reopening raises on a short all-in), clockwise odd-chip split from the dealer's left, and optional `ante`.

### Multi-Algorithm Pure-Domain AI Opponents & Headless Arena

Choose from **5 distinct AI opponent types** directly in the room waiting lobby — all non-LLM algorithms live in `poker-ai`, depend exclusively on `poker-core` (zero opponent HUD / MongoDB data-exploitation coupling), and run on sanitized hidden-information states (`GameStateSanitizer`):
- **Simple (`simple`)**: Fast rule-based heuristic baseline;
- **Monte Carlo (`monte_carlo`)**: Preflop chart + postflop Monte Carlo equity rollouts + board-texture dynamic sizing (`0.33x / 0.5x / 0.75x / 1.0x / 1.25x`), MDF fold-equity model, semi-bluffing (draws), and polarized bluffing;
- **IS-MCTS (`mcts`)**: Determinized Information-Set Monte Carlo Tree Search with UCB1 and native draw/bluff-aware rollouts on `poker-core`'s immutable `GameEngine`;
- **MCCFR GTO (`mccfr`)**: External-Sampling MCCFR self-play blueprint (6 abstract action slots + draw-aware bucketing) outputting Nash-approximate mixed strategies in `< 1 ms`;
- **ReAct LLM (`react`)**: Stateless Python LangChain ReAct agent via gRPC with bounded-timeout heuristic fallback.

All agents emit a **unified v2 decision telemetry schema** (`AgentDecision` with equity, pot odds, EV, simulations, confidence, candidate action probability/EV bars, strategic intent `VALUE / SEMI_BLUFF / BLUFF / POT_CONTROL / DEFEND / FOLD`, and board/search factor details). To keep live gameplay spoiler-free, AI telemetry is **never broadcast in-game** (not even on hand settlement) and is persisted exclusively for post-game **Replay**.

Run reproducible headless matchups directly against `poker-core` (with Duplicate Deals and per-hand chip conservation verification):
```bash
make arena ARENA_ARGS="--agents simple,monte_carlo,mcts,mccfr --hands 500 --seed 42"
```

### Hand Replay Viewer, AI Decision Reasoning & AI Coach Review

Completed hands are atomically saved to `data/replays/{sessionId}/` (persisted in Docker via the `replay-data:/app/data` volume) and reviewed directly from the Lobby "Replays" page (strictly isolated to sessions and hands the authenticated user participated in):
- Browse your past sessions and individual hands;
- Step backward/forward, play/pause, scrub timeline (with `AI` step markers), and jump to any street action with progressive board reveals;
- Toggle between **God View (all cards)** and **Self View (blind review)** — switching to Self View automatically hides opponent AI decision reasoning to prevent spoilers (with a manual toggle in the header);
- **Rich AI Decision Trace & Hand Overview**: Inspect each AI move's strategic intent badge, board/search factor pills (position, board texture, draw, blocker, hand bucket, MCTS worlds/depth, MCCFR blueprint hits), confidence/fallback indicator, candidate distribution bars, expandable full reasoning text, and a collapsible per-hand AI decisions quick-jump list;
- **AI Coach Review**: Click "AI Coach Review" with your choice of coach (`Monte Carlo`, `MCCFR GTO`, `IS-MCTS`) to reconstruct every decision point you played, grade each move (`Best / Good / Inaccuracy / Mistake`), inspect per-step EV loss, and compare your move against the AI's candidate distribution.

### Player Stats & Profile System

Tracks 7 poker statistics per player across three time windows (all-time / recent 500 hands / current session):

| Stat | Description | Visibility |
|------|-------------|------------|
| VPIP | Voluntarily Put $ In Pot % | Public |
| PFR | Pre-Flop Raise % | Public |
| 3Bet | Three-Bet % | Private |
| AF | Aggression Factor | Private |
| WTSD | Went To Showdown % | Private |
| W$SD | Won $ At Showdown % | Private |
| Fold CB | Fold to Continuation Bet % | Private |

Players are automatically classified into styles (TAG, LAG, Rock, Calling Station, etc.) based on VPIP/PFR ratios. Stats are persisted in MongoDB and updated after each hand.

### In-Game Hint System & 100vh 3-Zone Cockpit

Widescreen zero-scroll table layout combining a deep forest-emerald oval felt table on top with a docked 3-zone strategy cockpit below:
- **Left Zone**: Hero ivory classic red/black hole cards, stack, and inline PlayerHUD;
- **Center Zone**: Betting controls (Fold / Check-Call / Raise slider with `1/2 Pot`, `Pot`, `2x`, `Max` presets / All-In);
- **Right Zone**: Always-visible AI Hand Advisor (Simple / Standard / Detailed modes) with hand strength, pot odds, and factor breakdown.

### PlayerHUD & Profile Page

- **PlayerHUD** -- in-game overlay showing public stats (VPIP%, PFR%, hand count) for all players; expand to see your own private stats
- **Profile Page** -- dedicated page with stats grid, color-coded quality indicators, player-style card, and tabs for all-time / recent / session windows

### Internationalization (i18n)

Three locales supported via `i18next`: Simplified Chinese (`zh-CN`), Traditional Chinese (`zh-TW`), and English (`en`). Language preference is persisted in localStorage.

## Gameplay

### 1. Game Lobby

![Game Lobby](static/lobby.png)

### 2. Widescreen Table & Live AI Advisor

![Widescreen Table & Live AI Advisor](static/room.png)

100vh zero-scroll widescreen 3-zone cockpit: deep forest-emerald felt oval table on top, with Hero hand & HUD on the left, betting controls & quick presets in the center, and always-visible AI Hand Advisor on the right.

### 3. Hand Replay Viewer

![Hand Replay Viewer](static/replay.png)

Step-by-step hand playback across past sessions with street-by-street board reveals, timeline scrubbing, and God View / Self View toggles.

### 4. Player Profile & Analytics

![Player Profile & Analytics](static/profile.png)

Tracks 7 core poker statistics and player style classification across All Time, Last 500 Hands, and Current Session windows.

## Project Structure

```
texas/
├── poker-core/          # Pure game engine -- rules, chip-conserving pots, hand eval, immutable state
├── poker-ai/            # AI agents -- shared strength estimator, heuristic agent, HintAdvisor, gRPC bridge
├── poker-common/        # Shared WebSocket DTOs and the single authoritative poker_agent.proto
├── poker-server/        # Spring Boot server (STOMP + REST auth/replay + MongoDB)
├── poker-agent/         # Stateless Python LangChain ReAct AI agent (gRPC service)
├── poker-web/           # React + Vite frontend (Lobby, Game, Replay, Profile)
├── benchmarks/          # Cross-version black-box REST/STOMP concurrency benchmark suite
├── scripts/             # Architecture boundary checks (check_boundaries.py) & Docker smoke probe
├── docs/                # API docs, design specs, and Architecture Decision Records (docs/adr/)
├── AGENTS.md            # Agent collaboration guide, module boundaries, and dev workflow
└── Makefile             # Standardized build, test, boundary check, and Docker targets
```

### poker-core

Pure game engine with zero framework dependencies.

| Class | Description |
|-------|-------------|
| `GameEngine` | Core engine -- `startNewHand()`, `applyAction()`, blind logic, side pot calculation |
| `HandEvaluator` | Evaluates best 5-card hand from 7 cards (all hand ranks supported) |
| `GameState` | Immutable game snapshot -- board, players, pot, action history |
| `Action` hierarchy | `FoldAction`, `CheckAction`, `CallAction`, `BetAction`, `RaiseAction`, `AllInAction` |

### poker-ai

Pure-domain AI algorithms, unified v2 telemetry, headless experiment arena, and gRPC bridge.

| Class | Description |
|-------|-------------|
| `BuiltinAgent` / `AgentDecision` | Unified interface (`decideWithMeta`) & v2 telemetry (`DecisionMetrics`, `CandidateAction`, `details`) |
| `AgentRegistry` | Maps `simple`, `monte_carlo`, `mcts`, `mccfr`, `react` to live `BuiltinAgent` instances |
| `MonteCarloAgent` | Monte Carlo equity + EV softmax + board-texture sizing (`BetSizingPolicy`) + pure-GTO bluffing |
| `IsMctsAgent` | Determinized IS-MCTS with UCB1 and native draw/bluff-aware rollouts on `GameEngine` |
| `MccfrTrainer` / `MccfrAgent` | External-Sampling MCCFR self-play blueprint & sub-millisecond Nash mixed-strategy inference |
| `SimpleHoldemAgent` | Fast heuristic baseline agent |
| `AgentArena` / `ArenaCli` | Headless `poker-core` benchmark runner (`make arena`) with Duplicate Deals & chip-conservation checks |
| `GrpcAgentBridge` | Delegates decisions to Python ReAct agent via gRPC with local fallback |
| `HintAdvisor` | Provides fold/call/raise hints to human players |

### poker-common

Shared protocol messages (~20 classes) for WebSocket communication and the protobuf definition (`poker_agent.proto`).

### poker-server

Spring Boot application (port 8080).

| Component | Description |
|-----------|-------------|
| `ClientMessageHandler` | STOMP message controller -- lobby, room, and game actions |
| `GameRoom` | Room lifecycle -- virtual-thread actor (`VirtualThreadRoomActor`), disconnect grace/reconnection, bot management, hand settlement |
| `RoomModePolicy` / `RoomChipLedger` | Decoupled Tournament / Classic mode rules and zero-sum chip accounting |
| `RoomManager` | Manages all active `GameRoom` instances |
| `BroadcastService` | STOMP message broadcasting |
| `GameStateProjection` | Converts internal state to client-facing view (hides opponent cards) |
| `ReplayRecorder` | Records hand history to `data/replays/` |
| `PlayerStatsService` | Post-hand stats processing -- updates MongoDB player profiles |
| `StatsCalculator` | Pure-logic stats computation (VPIP, PFR, 3Bet, AF, WTSD, W$SD, Fold CB) |
| `PlayerProfile` | MongoDB entity -- player stats across 3 time windows + style classification |
| `HintAdvisor` | Analyzes current hand and provides fold/call/raise hints to human players |

### poker-agent

Python LangChain ReAct agent (gRPC service, port 9090).

| Module | Description |
|--------|-------------|
| `agent.react_agent` | Core ReAct agent -- LLM-powered with heuristic fallback |
| `agent.prompt_builder` | Builds prompts for player and advisor modes |
| `agent.output_parser` | Parses LLM output into valid legal actions |
| `tools.hand_evaluation` | Estimates hand strength |
| `tools.pot_odds` | Calculates pot odds and required equity |
| `tools.opponent_modeling` | Opponent behavior analysis |
| `tools.history_analysis` | Action history analysis |
| `grpc.server` | gRPC server implementing `PokerAgent` service |

### poker-web

React frontend with STOMP over WebSocket.

| Component | Description |
|-----------|-------------|
| `App.jsx` | Root -- login, lobby, or game room views |
| `WebSocketContext` | STOMP connection provider |
| `Lobby` | Room list, create/join rooms |
| `Game` | Game table, action bar, bot management |
| `Board` | Community cards and pot display |
| `ActionBar` | Player actions (fold/check/call/bet/raise/all-in) with live turn countdown bar and incomplete all-in raise lock |
| `Replay` / `DecisionTraceCard` | Step-by-step hand replay, God/Self blind review, AI decision reasoning trace cards, and AI Coach review |
| `PlayerHUD` | In-game stats overlay -- public stats for all, private stats for self |
| `Profile` | Profile page -- stats grid, style card, color-coded indicators |
| `HintPanel` | Hint display with 3 view modes (Simple / Standard / Detailed) |
| `usePlayerStats` | Hook subscribing to STOMP topics for real-time stats updates |
| `i18n/` | i18next setup with 6 namespaces: common, game, lobby, profile, hint, room |

## Prerequisites

| Component | Version |
|-----------|---------|
| JDK | 21+ |
| Maven | 3.8+ |
| Python | 3.11+ |
| [uv](https://docs.astral.sh/uv/) | Latest |
| Node.js | 20+ |
| MongoDB | 6.0+ (optional, for player stats persistence) |

## Quick Start

### 1. Build Java Backend

```bash
mvn clean install -DskipTests
```

### 2. Start Python AI Agent (gRPC, port 9090)

```bash
cd poker-agent
uv sync
uv run python -m poker_agent.grpc.server --config config/default.yaml --bind 0.0.0.0:9090
```

### 3. Start Java Backend (gRPC mode)

```bash
mvn spring-boot:run -pl poker-server \
  -Dspring-boot.run.arguments='--agent.type=grpc --agent.grpc.host=localhost --agent.grpc.port=9090'
```

Or use simple mode (no Python agent needed):

```bash
mvn spring-boot:run -pl poker-server
```

### 4. Start Frontend

```bash
cd poker-web
npm install
npm run dev
```

Open http://localhost:3000 in your browser.

### Docker Compose (Recommended)

Docker Compose starts all four services (frontend, backend, AI agent, MongoDB) in one command:

```bash
docker compose up --build
```

| Service | URL | Description |
|---------|-----|-------------|
| Frontend | http://localhost:3000 | React app |
| Backend | http://localhost:8080 | Spring Boot API + WebSocket |
| AI Agent | localhost:9090 | Python gRPC agent |
| MongoDB | localhost:27017 | Player profile storage |

**Custom LLM configuration** -- pass environment variables directly:

```bash
LLM_API_KEY=sk-xxx LLM_MODEL=gpt-4o LLM_BASE_URL=https://api.openai.com/v1 docker compose up --build
```

Or create a `.env` file in the project root:

```bash
LLM_API_KEY=sk-xxx
LLM_MODEL=gpt-4o
LLM_BASE_URL=https://api.openai.com/v1
LLM_PROVIDER=openai
```

**Useful commands:**

```bash
# Start in background (detached mode)
docker compose up -d --build

# View logs
docker compose logs -f            # all services
docker compose logs -f backend    # single service

# Stop all services
docker compose down

# Stop and remove volumes (clears MongoDB data)
docker compose down -v
```

### One-Click Start Script

```bash
#!/bin/bash
set -e

PROJECT_DIR="$(cd "$(dirname "$0")" && pwd)"

echo "=== Starting Python Agent (port 9090) ==="
cd "$PROJECT_DIR/poker-agent"
uv run python -m poker_agent.grpc.server --config config/default.yaml --bind 0.0.0.0:9090 &
AGENT_PID=$!
sleep 2

echo "=== Starting Java Backend (port 8080) ==="
cd "$PROJECT_DIR"
mvn spring-boot:run -pl poker-server \
  -Dspring-boot.run.arguments='--agent.type=grpc --agent.grpc.host=localhost --agent.grpc.port=9090' &
SERVER_PID=$!
sleep 5

echo "=== Starting Frontend (port 5173) ==="
cd "$PROJECT_DIR/poker-web"
npm run dev &
WEB_PID=$!

echo ""
echo "All services started:"
echo "  Frontend:  http://localhost:5173"
echo "  Backend:   http://localhost:8080"
echo "  Agent:     localhost:9090 (gRPC)"
echo ""
echo "Press Ctrl+C to stop all services"

trap "kill $AGENT_PID $SERVER_PID $WEB_PID 2>/dev/null; exit" SIGINT SIGTERM
wait
```

## Configuration

### Agent Config (`poker-agent/config/default.yaml`)

```yaml
name: ProPokerAgent
mode: player
llm:
  provider: openai       # openai / anthropic / ollama
  model: gpt-4o-mini
  # api_key: sk-...      # or set OPENAI_API_KEY env var
  temperature: 0.7
tools:
  hand_evaluation: { enabled: true }
  pot_odds: { enabled: true }
  opponent_modeling: { enabled: true }
  history_analysis: { enabled: true }
memory:
  persistence: file      # memory / file
  file_path: ./data/memory
```

### Backend Config

| Parameter | Default | Description |
|-----------|---------|-------------|
| `agent.type` | `simple` | `simple` for built-in AI, `grpc` for Python agent |
| `agent.grpc.host` | `localhost` | Agent gRPC host |
| `agent.grpc.port` | `9090` | Agent gRPC port |
| `agent.grpc.timeout-ms` | `4000` | Decision timeout (ms), falls back on timeout |
| `poker.virtual-threads.enabled` | `false` | Enable JDK 21 virtual threads for `aiExecutor` and `ioExecutor` (ADR-008) |
| `poker.virtual-threads.ai-max-concurrency` | `64` | Semaphore concurrency cap for virtual-thread `aiExecutor` (`<= 0` for unbounded, ADR-009) |
| `poker.virtual-threads.io-max-concurrency` | `64` | Semaphore concurrency cap for virtual-thread `ioExecutor` (`<= 0` for unbounded, ADR-009) |
| `poker.ws.heartbeat-ms` | `5000` | STOMP bidirectional heartbeat interval (ms) |
| `poker.room.disconnect-grace-ms` | `120000` | Disconnect seat-retention grace period (ms) |
| `poker.room.human-turn-timeout-ms` | `30000` | Normal online turn & first disconnected turn timeout (ms) |
| `poker.room.disconnected-turn-timeout-ms` | `10000` | Shortened turn timeout after confirmed disconnect or consecutive AFK (ms) |

Observability endpoints (Actuator + Micrometer Prometheus, ADR-009): `/actuator/health`, `/actuator/metrics`, `/actuator/prometheus` (expose internally only; `poker-web/nginx.conf` does not proxy `/actuator/`).

## gRPC Service Definition

```protobuf
service PokerAgent {
  rpc Register(RegisterRequest) returns (RegisterResponse);
  rpc MakeDecision(DecisionRequest) returns (ActionResponse);
  rpc Ping(PingRequest) returns (PingResponse);
}
```

## Ports

| Service | Port | Protocol |
|---------|------|----------|
| Frontend | 3000 | HTTP |
| Backend | 8080 | HTTP / WebSocket (STOMP) |
| AI Agent | 9090 | gRPC |

## Standard Development & Verification Commands (Makefile)

All build, test, and smoke-check entrypoints are unified in [Makefile](Makefile) and shared directly with [.github/workflows/ci.yml](.github/workflows/ci.yml):

```bash
make help               # List all standard targets
make check              # Full CI-equivalent verification (boundaries + Java + Python + Web)
make check-boundaries   # Verify module boundaries & single .proto source
make test-java          # mvn verify -B
make test-python        # uv sync --extra dev + generate_proto.py + pytest -v
make install-web        # npm ci (first-time frontend install)
make test-web           # npm run lint && npm run build
make docker-up          # docker compose up -d --build
make docker-smoke       # Probe running stack (/health, :3000, gRPC Ping)
make docker-down        # docker compose down
```

See [AGENTS.md](AGENTS.md) and [docs/adr/README.md](docs/adr/README.md) for module boundaries and architectural decisions.

## API Reference

See [docs/api/server-api.md](docs/api/server-api.md) for the full WebSocket API reference.

## Roadmap

### Near-term (P0)

- [x] Docker Compose deployment & health checks (`/health` + `make docker-smoke`)
- [x] GitHub Actions CI & unified `Makefile` entrypoints (boundaries, Java, Python, frontend lint & build)
- [x] Frontend i18n (zh-CN / zh-TW / en)
- [x] Player stats & profile system (MongoDB + accurate 500-hand ring-buffer window)
- [x] In-game hint system (3 view modes docked in 100vh 3-zone cockpit)
- [x] Core server unit tests (chip conservation, min-raise, hole-card privacy, room lifecycle, auth & replay store)
- [x] `.env.example` & single-source `.proto` governance

### Mid-term (P1)

- [x] Lightweight session-token authentication & auto-restore (STOMP + REST)
- [x] Game replay viewer (REST API + frontend step-by-step playback + God/Self view + AI Coach review)
- [x] Replay-only AI decision reasoning trace (zero in-game telemetry spoiler, 6 strategic intents, board/search factors, expandable reasoning & blind-review auto-hide)
- [x] Disconnect detection & reconnection recovery (5s STOMP heartbeat, 120s grace period, 30s→10s AFK/disconnect timeout, sit-out & host handover)
- [x] Decoupled Tournament / Classic game modes, zero-sum chip ledger & WSOP fairness rules (incomplete all-in raise lock, clockwise odd-chip split, optional ante)

### Long-term (P2)

- [x] Advanced agent strategies -- Monte Carlo, IS-MCTS, MCCFR GTO blueprint & headless `AgentArena`
- [x] Runtime upgrade (JDK 21 + Spring Boot 3.4 + `sealed Action` + optional Virtual Threads, ADR-008)
- [x] Lightweight Actor concurrency model (`VirtualThreadRoomActor`, ADR-010, [5-way benchmark](docs/benchmarks/actor-concurrency-comparison.md)) & observability (Actuator + Micrometer Prometheus + VT Semaphore backpressure, ADR-009)

### Future Outlook (To Be Continued)

- [ ] Multi-instance horizontal scaling -- distributed room routing, session stickiness, and fault recovery beyond single-node in-memory actors
- [ ] Deeper poker AI research -- larger-scale CFR / real-time subgame solving, and hybrid LLM coaching grounded in exact solver EV analysis

## License

MIT
