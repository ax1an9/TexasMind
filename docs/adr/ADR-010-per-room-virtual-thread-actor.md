# ADR-010: Per-Room Virtual-Thread Queue Actor (`VirtualThreadRoomActor`)

- **Status**: Accepted (supersedes [ADR-001](ADR-001-room-concurrency-model.md))
- **Date**: 2026-12-15

## Context

[ADR-001](ADR-001-room-concurrency-model.md) serialized `GameRoom` state transitions with a per-room `ReentrantLock`, and [ADR-008](ADR-008-jdk21-spring-boot-3-and-virtual-threads.md) upgraded the runtime to JDK 21. To evaluate whether a zero-dependency Actor model simplifies concurrency invariants without hurting latency or throughput, we implemented two comparison branches and benchmarked all five configurations on the same black-box STOMP/REST workload (30 concurrent rooms × 5 hands, see [actor-concurrency-comparison.md](../benchmarks/actor-concurrency-comparison.md)):

1. **Baseline (`main`)**: `ReentrantLock` per room (platform threads & virtual threads).
2. **Scheme 2A (`exp/actor-vt-queue`)**: Dedicated JDK 21 virtual thread + `LinkedBlockingQueue` per room.
3. **Scheme 2B (`exp/actor-mailbox`)**: Lock-free `ConcurrentLinkedQueue` mailbox + `AtomicBoolean` batch drain on a shared executor.

## Decision

Adopt **Scheme 2A (`VirtualThreadRoomActor`)** in `poker-server` as the room concurrency model:

1. **Single-writer virtual thread per room**:
   - Each `GameRoom` owns a `VirtualThreadRoomActor` running a serial event loop (`mailbox.take()`) on a dedicated virtual thread (`room-actor-<roomId>`).
   - State-mutating commands that do not need a synchronous return (`setReady`, `startNewHand`, `applyAction`, `sendRoomStateToUser`, AI/timer callbacks) use non-blocking `actor.tell(...)`, keeping STOMP inbound threads, `turnScheduler`, and `aiExecutor` non-blocking.
   - Request-response operations (`join`, `removePlayer`, `addBot`, `removeBot`, `fillRoomCreatedMessage`, `getHint` snapshot capture) use `actor.ask(...)` with re-entrancy detection (if already on the room's actor thread, execute inline).
   - High-frequency lobby reads (`getStatus()`, `getPlayerCount()`) read `volatile` snapshots without queueing behind room commands.
2. **Strict zero-I/O inside the actor loop**:
   - All blocking I/O and heavy computation (gRPC AI calls, MongoDB stats writes, replay file writes, `HintAdvisor` analysis) still run outside the actor thread on `aiExecutor` / `ioExecutor` (with `Semaphore` backpressure from [ADR-009](ADR-009-observability-and-vt-backpressure.md)).
   - Async callbacks capture immutable `GameState` snapshots and re-verify `handNumber` and `currentPlayer` inside the actor thread before applying actions.
3. **Deterministic lifecycle shutdown**:
   - When the last human player leaves and the room transitions to `CLOSED`, `actor.stop()` enqueues a `POISON_PILL` sentinel so the virtual thread exits cleanly without leaking.

## Consequences

- **Pros**:
  - Eliminates explicit `ReentrantLock` boilerplate and missed-lock hazards across `GameRoom`.
  - Matches baseline throughput (6.84 hands/s, +3.0% actions/s) and improves P95 Action RTT (5.46ms vs 5.79ms), outperforming Scheme 2B by 10–17% on turn-based poker workloads.
  - Clean per-room thread naming (`room-actor-<roomId>`) simplifies logs and stack traces.
- **Cons**:
  - Relies on JDK 21 virtual threads (requires JDK 21+, already mandated by ADR-008).
  - Unit tests that invoke asynchronous `tell()` commands (e.g., `startNewHand`) before asserting state synchronously must synchronize via `awaitIdle()` or polling.
