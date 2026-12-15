# ADR-001: Single-Room ReentrantLock with Shared Bounded Executors

- **Status**: Superseded by [ADR-010](ADR-010-per-room-virtual-thread-actor.md)
- **Date**: 2026-12-11

## Context

Each `GameRoom` receives concurrent events from STOMP message threads, asynchronous AI decision workers, disconnect listeners, and turn timeout timers. Previously, each room allocated its own unbounded `Executors.newCachedThreadPool()` without shutdown, executed MongoDB persistence while holding `lock`, read `currentGameState` without synchronization in async lambdas, and never unregistered closed rooms from `RoomManager`.

## Decision

Retain a single `ReentrantLock` per `GameRoom` for state serialization, combined with strict operational rules:
1. **No I/O inside `lock`**: AI gRPC calls, MongoDB stats writes, and replay disk writes must run outside `lock` on shared, Spring-managed bounded executors (`aiExecutor`, `ioExecutor`, `turnScheduler`).
2. **Immutable snapshot handoff**: Capture immutable `GameState` and `handNumber` under `lock` before submitting async tasks; re-verify `handNumber` and `currentPlayer` after re-acquiring `lock`.
3. **Lifecycle cleanup**: When a room transitions to `CLOSED`, cancel pending turn timers and remove the room from `RoomManager`.

## Alternatives Considered

- **Lightweight zero-dependency Actor (Mailbox + shared executor)**: Eliminates explicit locks and prevents missed-lock bugs, but requires converting synchronous return methods (`join`, `getHint`) and room queries to async callbacks/snapshots. Deferred to a future dedicated comparison branch.
- **Akka / Pekko**: Heavyweight distributed dependency, unnecessary for single-node turn-based poker.

## Consequences

- Minimal disruption to existing Spring Boot / STOMP controllers and unit tests.
- Contributors must uphold the "no I/O inside `lock`" invariant during reviews.
