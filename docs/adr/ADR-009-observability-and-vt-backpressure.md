# ADR-009: Observability (Actuator + Micrometer Prometheus) and Virtual-Thread Backpressure

- **Status**: Accepted
- **Date**: 2026-12-15

## Context

Following [ADR-008](ADR-008-jdk21-spring-boot-3-and-virtual-threads.md), `poker-server` supports optional JDK 21 virtual threads for `aiExecutor` and `ioExecutor`. Two production-readiness gaps remained:

1. **Observability**: `poker-server` exposed only a custom `/health` endpoint and structured logs, with no standard JVM/HTTP/domain metrics for Prometheus scraping or concurrency benchmark diagnostics.
2. **Virtual-thread backpressure**: Switching `aiExecutor`/`ioExecutor` from bounded `ThreadPoolExecutor` to unbounded `Executors.newThreadPerTaskExecutor` removed concurrency limits, risking downstream gRPC or MongoDB saturation under burst load.

## Decision

1. **Spring Boot Actuator + Micrometer Prometheus (`poker-server` only)**:
   - Add `spring-boot-starter-actuator` and `micrometer-registry-prometheus` strictly to `poker-server` (preserving zero framework dependencies in `poker-core` and `poker-ai`).
   - Keep the existing `/health` endpoint untouched for backward compatibility with `scripts/smoke_docker.sh`.
   - Expose `/actuator/health`, `/actuator/info`, `/actuator/metrics`, and `/actuator/prometheus`.
   - Introduce `PokerMetrics` and `PokerMetricsBinder` to publish domain and runtime metrics:
     - `texasholdem.rooms.active` (Gauge)
     - `texasholdem.sessions.online` (Gauge)
     - `texasholdem.executor.vt.permits.available` & `texasholdem.executor.vt.inflight` (Gauges, tagged by `executor=ai|io`)
     - `texasholdem.hands.started`, `texasholdem.hands.settled`, `texasholdem.turns.timeout` (Counters)
     - `texasholdem.ai.decision.duration` (Timer, tagged by `agent`, `fallback`)
     - `texasholdem.settlement.io.duration` (Timer, tagged by `outcome=success|error`)
2. **Semaphore-Based Backpressure for Virtual Threads**:
   - Wrap virtual-thread executors in `BoundedVirtualThreadExecutor`, acquiring a `Semaphore` permit inside the virtual thread (so waiting parks the virtual thread rather than blocking caller threads like `turnScheduler` or STOMP inbound threads).
   - Configure concurrency caps via `poker.virtual-threads.ai-max-concurrency` (default `64`) and `poker.virtual-threads.io-max-concurrency` (default `64`). Setting `<= 0` opts into unbounded virtual threads for benchmark comparison.

## Consequences

- **Pros**:
  - Out-of-the-box Prometheus scraping (`/actuator/prometheus`) for JVM, Tomcat, and poker domain metrics.
  - Predictable downstream concurrency ceiling under virtual threads without carrier-thread blocking.
  - Zero impact on `poker-core`, `poker-ai`, or default 4-container Docker startup.
- **Cons**:
  - Adds Actuator + Micrometer runtime overhead (negligible in practice) to `poker-server`.
  - Under extreme burst load exceeding `maxConcurrency`, virtual threads queue on the `Semaphore` rather than failing fast.
