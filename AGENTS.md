# TexasMind Agent Collaboration Guide

This file is the authoritative rule entry point for maintainers and coding agents working in this repository.

## Project Overview

TexasMind is a multiplayer online Texas Hold'em platform supporting human vs. AI gameplay:
- **Java Backend** (`poker-core`, `poker-common`, `poker-ai`, `poker-server`, `poker-app`): JDK 8 + Spring Boot 2.7 + STOMP/WebSocket + MongoDB.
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

- **Lock discipline (`GameRoom`)**: While holding `GameRoom.lock`, perform only fast in-memory state transitions and immutable snapshot creation. **Never** call gRPC, MongoDB, disk I/O, or `Thread.sleep` while holding the lock.
- **Async callback validation**: Asynchronous AI or timer callbacks must capture immutable `GameState` snapshots before releasing the lock, and re-verify `handNumber` and current actor after re-acquiring the lock.
- **Hole-card privacy**: `GameStateProjection` must **never** expose non-viewer hole cards unless the hand genuinely reached showdown (`>= 2` non-folded players at `SHOWDOWN`/`SETTLED`).
- **Action timeline accuracy**: Always serialize `action.getPhase()` (the phase when the action occurred), never overwrite it with the current `state.getPhase()`.
- **Protobuf single source of truth**: Edit only `poker-common/src/main/proto/poker_agent.proto`. Generated Java/Python stubs are build artifacts and must not be hand-edited or committed.
- **Python tool schema**: Every `PokerTool` in `poker-agent` must define an explicit Pydantic `args_schema` for reliable LangChain tool calling.
- **Clean VCS boundary**: Keep local dev notes, agent tooling directories (`.claude/`, `.gemini/`, `.venv/`, `node_modules/`, `data/`), and generated protobuf stubs ignored and out of commits.

## Verification Commands

Run these non-interactive checks before finishing changes (report any skipped checks if local toolchains are unavailable):

- **Java tests & build** (from repo root, requires JDK 8+ and Maven 3.8+):
  ```bash
  mvn verify -B
  ```
- **Python agent tests** (from `poker-agent/`, requires Python 3.11+ and `uv`):
  ```bash
  cd poker-agent && uv sync --extra dev && uv run python scripts/generate_proto.py && uv run pytest -v
  ```
- **Frontend lint & build** (from `poker-web/`, requires Node 20+):
  ```bash
  cd poker-web && npm ci && npm run lint && npm run build
  ```
- **Architecture & boundary check** (from repo root, requires `python3`):
  ```bash
  python3 scripts/check_boundaries.py
  ```
- **Full stack Docker deployment** (from repo root, requires running Docker daemon and `.env` if using external LLM):
  ```bash
  docker compose up --build
  ```

## Architecture Decision Records (ADR)

Read relevant ADRs before changing architecture, concurrency, protocol contracts, or persistence:
- Index: [docs/adr/README.md](docs/adr/README.md)

When making a new architectural trade-off or superseding an existing decision, add or update the corresponding ADR in the same change.
