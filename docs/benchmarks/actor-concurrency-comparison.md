# Concurrency Model Benchmark: ReentrantLock vs Actor 2A (VT+Queue) vs Actor 2B (Mailbox Drain)

- **Date**: 2026-12-15
- **Runtime**: OpenJDK 21 (`-Xms256m -Xmx512m`), Spring Boot 3.4.5
- **Workload**: `benchmarks/load_test.py` — 30 concurrent rooms, 2 `simple` bots/room, 5 hands/room (150 hands total), `seed=42`, preceded by a 5-room × 2-hand JIT warmup.
- **Branches Compared**:
  - `main` (`fd5796d`): `ReentrantLock` per room (`main-lock-platform`, `main-lock-vt`)
  - `exp/actor-vt-queue` (`5ef702c`, **Scheme 2A — adopted**): dedicated virtual thread + `LinkedBlockingQueue` per room (`actor-2a-vt-queue`)
  - `exp/actor-mailbox` (`665fc4a`, **Scheme 2B**): lock-free `ConcurrentLinkedQueue` mailbox + `AtomicBoolean` batch drain (`actor-2b-mailbox-platform`, `actor-2b-mailbox-vt`)

## Results

| Metric | `main-lock-platform` (baseline) | `main-lock-vt` | `actor-2a-vt-queue` | `actor-2b-mailbox-platform` | `actor-2b-mailbox-vt` |
| --- | ---: | ---: | ---: | ---: | ---: |
| Rooms Completed | 30 / 30 | 30 / 30 | 30 / 30 | 30 / 30 | 30 / 30 |
| Hands Completed | 150 / 150 | 150 / 150 | 150 / 150 | 150 / 150 | 150 / 150 |
| Actions Completed | 501 | 513 | 516 | 503 | 505 |
| Total Duration (s) | 21.92 | 22.90 (+4.4%) | 21.92 (-0.0%) | 26.46 (+20.7%) | 24.50 (+11.8%) |
| Throughput (hands/s) | 6.84 | 6.55 (-4.3%) | 6.84 (+0.0%) | 5.67 (-17.1%) | 6.12 (-10.5%) |
| Throughput (actions/s) | 22.85 | 22.40 (-2.0%) | 23.54 (+3.0%) | 19.01 (-16.8%) | 20.61 (-9.8%) |
| Action RTT P50 (ms) | 1.62 | 1.78 (+9.9%) | 1.82 (+12.3%) | 1.81 (+11.7%) | 1.95 (+20.4%) |
| Action RTT P95 (ms) | 5.79 | 9.07 (+56.6%) | 5.46 (-5.7%) | 5.21 (-10.0%) | 6.64 (+14.7%) |
| Action RTT P99 (ms) | 10.97 | 12.57 (+14.6%) | 12.04 (+9.8%) | 14.83 (+35.2%) | 12.10 (+10.3%) |
| Action RTT Max (ms) | 16.78 | 16.25 (-3.2%) | 17.42 (+3.8%) | 20.11 (+19.8%) | 14.01 (-16.5%) |
| Auth Latency P50 (ms) | 58.05 | 50.64 (-12.8%) | 56.53 (-2.6%) | 57.03 (-1.8%) | 60.04 (+3.4%) |
| Auth Latency P95 (ms) | 71.12 | 76.60 (+7.7%) | 67.74 (-4.8%) | 85.77 (+20.6%) | 80.88 (+13.7%) |
| Errors | 1 | 1 | 1 | 3 | 0 |
| Timeouts | 0 | 0 | 0 | 0 | 0 |

## Key Takeaways

1. **Scheme 2A (`VirtualThreadRoomActor`) matches `ReentrantLock` throughput (6.84 hands/s, +3.0% actions/s) and improves P95 Action RTT (5.46ms vs 5.79ms)** while eliminating explicit lock management in `GameRoom` and freeing STOMP inbound threads from synchronous state execution via fire-and-forget `tell()`.
2. **Scheme 2B (`MailboxRoomActor`) is 10–17% slower in throughput** on turn-based poker workloads because sparse single-message arrivals cannot amortize batch draining, paying a scheduler handoff on nearly every message.
3. **Decision**: Adopt Scheme 2A (`VirtualThreadRoomActor`) on `main` (see [ADR-010](../adr/ADR-010-per-room-virtual-thread-actor.md)) and retain `exp/actor-mailbox` as a reference branch.
