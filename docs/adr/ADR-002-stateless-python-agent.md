# ADR-002: Stateless Python ReAct Agent with Request-Scoped Context

- **Status**: Accepted
- **Date**: 2026-12-11

## Context

Previously, `GrpcAgentBridge` hardcoded `game_id = "default"` and Python's `AgentRegistry` cached one stateful `PokerReactAgent` per `game_id` with shared local file persistence (`./data/memory`). Multiple rooms and multiple bots at the same table polluted each other's memory, `new_hand()` was never called, and concurrent file writes had no locking.

## Decision

Make `poker-agent` **stateless across requests**:
1. Java passes a real scoped identifier (`roomId:seatId` / `gameId`) and full per-hand `action_history` with accurate `phase` values in `DecisionRequest`.
2. Python `PokerReactAgent` executes each `MakeDecision` call using only the request's `GameStateView`, `legal_actions`, and `timing`—without cross-request mutable memory or local file persistence.
3. Enforce strict `asyncio.wait_for` timeouts around LLM execution and explicit Pydantic `args_schema` on LangChain tools, with a clean heuristic fallback.

## Alternatives Considered

- **Stateful LRU/TTL cache keyed by `(game_id, seat_id)` in Python**: Keeps multi-hand Python memory, but duplicates player-profile state already stored by Java in MongoDB and complicates horizontal scaling.

## Consequences

- Zero memory leaks, zero cross-bot memory contamination, and zero file-lock corruption in `poker-agent`.
- If multi-hand opponent profiles are needed by the LLM later, Java should pass opponent stats (VPIP/PFR/style) from MongoDB inside `DecisionRequest`.
