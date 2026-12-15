# TexasMind Agent Collaboration Guide

This file is the authoritative rule entry point for maintainers and coding agents working in this repository.

## Project Overview

TexasMind is a multiplayer online Texas Hold'em platform supporting human vs. AI gameplay:
- **Java Backend** (`poker-core`, `poker-common`, `poker-ai`, `poker-server`, `poker-app`): JDK 21 + Spring Boot 3.4 + STOMP/WebSocket + MongoDB.
- **Python AI Agent** (`poker-agent`): Python 3.11+ + `grpc.aio` + LangChain ReAct agent with heuristic fallback.
- **Web Frontend** (`poker-web`): React + Vite + STOMP/SockJS + `i18next` (`zh-CN`, `zh-TW`, `en`).

## Module Boundaries (Strict DAG)

```text
poker-web ──(STOMP/JSON)──► poker-server ──► poker-ai ──► poker-core
                                 │               │
                                 ├──► poker-common ◄──────┘
                                 │        ▲ (single .proto source)
                                 └──(gRPC)┴──► poker-agent (Python)
```

1. **`poker-core`** (pure domain engine):
   - Zero framework dependencies (no Spring, gRPC, Jackson, MongoDB, or I/O).
   - Core state models (`GameState`, `PlayerState`, `PotInfo`) must remain immutable snapshots.
   - Chip conservation invariant: total chips across all players + total pot must remain constant across every transition.
2. **`poker-common`** (shared contract layer):
   - Holds WebSocket protocol DTOs and the **single authoritative** `poker-common/src/main/proto/poker_agent.proto`.
   - Must not contain game rules or depend on `poker-core` engine / `poker-server`.
3. **`poker-ai`** (AI abstraction & gRPC bridge):
   - Depends on `poker-core` and `poker-common`.
   - Must fall back gracefully to local heuristic agent on gRPC error/timeout.
4. **`poker-server`** (application orchestration):
   - Manages STOMP messaging, room lifecycle, MongoDB player stats, and hand replay storage.
   - Must not duplicate game rules from `poker-core`.
5. **`poker-agent`** (stateless Python inference microservice):
   - Communicates exclusively via gRPC; must not connect to MongoDB directly or rely on shared mutable local files across games.
6. **`poker-web`** (presentation & interaction):
   - Never mutate React state in place; never derive authoritative poker rules client-side; all user-facing strings must go through `i18n`.

## Critical Operational & Code Invariants

- **Actor concurrency discipline (`GameRoom` / `VirtualThreadRoomActor`)**: All mutable room state transitions execute serially on the room's dedicated virtual-thread actor loop (ADR-010). **Never** call gRPC, MongoDB, disk I/O, or `Thread.sleep` inside an actor command; offload blocking work to `aiExecutor` / `ioExecutor` (with `Semaphore` backpressure, ADR-009).
- **Async callback validation**: Asynchronous AI or timer callbacks must capture immutable `GameState` snapshots inside the actor loop before dispatching, and re-verify `handNumber` and current actor when the callback command runs back on the room actor.
- **Hole-card privacy**: `GameStateProjection` must **never** expose non-viewer hole cards unless the hand genuinely reached showdown (`>= 2` non-folded players at `SHOWDOWN`/`SETTLED`).
- **Replay access control**: `ReplayController` must enforce both session-level and per-hand participant isolation (`403 Forbidden` for non-participants) and lock `/analyze` to the authenticated caller's own seat (`userId`).
- **Pure-domain AI invariant**: All non-LLM algorithms in `poker-ai` must depend solely on `poker-core` (zero MongoDB / opponent HUD exploitation coupling) and run on `GameStateSanitizer`-redacted snapshots.
- **Action timeline accuracy**: Always serialize `action.getPhase()` (the phase when the action occurred), never overwrite it with the current `state.getPhase()`.
- **Protobuf single source of truth**: Edit only `poker-common/src/main/proto/poker_agent.proto`. Generated Java/Python stubs are build artifacts and must not be hand-edited or committed.
- **Python tool schema**: Every `PokerTool` in `poker-agent` must define an explicit Pydantic `args_schema` for reliable LangChain tool calling.
- **Clean VCS boundary**: Keep local dev notes, agent tooling directories (`.claude/`, `.gemini/`, `.venv/`, `node_modules/`, `data/`), and generated protobuf stubs ignored and out of commits.

## AI Development Workflow

Follow this fixed loop for all changes in this repository (use `Makefile` targets instead of writing ad-hoc test/probe scripts):

1. **Read rules & ADRs first**: Check `AGENTS.md` boundaries and relevant files under `docs/adr/` before modifying architecture, concurrency, protocol contracts, or persistence.
2. **Align on trade-offs before large refactors**: Present pros/cons and migration cost first; keep major architectural experiments (e.g., Actor concurrency rewrite) on separate comparison branches.
3. **Fast per-module feedback while iterating**:
   - Java changes: `make test-java`
   - Python agent changes: `make test-python`
   - Frontend changes: `make test-web` (run `make install-web` once if `node_modules` is missing)
   - Proto / module boundary changes: `make check-boundaries`
4. **Pre-delivery verification**:
   - Standard changes: `make check` (runs boundaries + Java + Python + Frontend, identical to CI).
   - Dockerfile, `docker-compose.yml`, port, or cross-service contract changes: `make docker-up && make docker-smoke`.
5. **Clean commit**: Verify `git status` contains no local tooling or build artifacts, update ADRs in the same change if an architectural decision changed, and commit cleanly.

## Verification Commands

All verification entrypoints are standardized in [Makefile](Makefile) and shared with [.github/workflows/ci.yml](.github/workflows/ci.yml):

```bash
make help               # List all standard targets
make check              # Full CI-equivalent check (boundaries + Java + Python + Web)
make check-boundaries   # Architecture & single .proto source check
make test-java          # mvn verify -B
make test-python        # uv sync --extra dev + generate_proto.py + pytest -v
make test-web           # npm run lint && npm run build (run `make install-web` first if needed)
make arena              # Run headless poker-core AgentArena benchmark (override ARENA_ARGS="...")
make docker-up          # docker compose up -d --build
make docker-smoke       # Run scripts/smoke_docker.sh (/health, :3000, gRPC Ping)
make docker-down        # docker compose down
```

## Architecture Decision Records (ADR)

Read relevant ADRs before changing architecture, concurrency, protocol contracts, or persistence:
- Index: [docs/adr/README.md](docs/adr/README.md)

When making a new architectural trade-off or superseding an existing decision, add or update the corresponding ADR in the same change.
