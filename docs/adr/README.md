# Architecture Decision Records (ADR)

This directory records key architectural trade-offs and constraints for TexasMind.

| ID | Title | Status |
|---|---|---|
| [ADR-001](ADR-001-room-concurrency-model.md) | Single-Room ReentrantLock with Shared Bounded Executors | Superseded by ADR-010 |
| [ADR-002](ADR-002-stateless-python-agent.md) | Stateless Python ReAct Agent with Request-Scoped Context | Accepted |
| [ADR-003](ADR-003-stats-sliding-window.md) | Embedded Ring-Buffer Sliding Window for Player Stats | Accepted |
| [ADR-004](ADR-004-core-rules-invariants.md) | Core Texas Hold'em Rules Invariants & Scope | Accepted |
| [ADR-005](ADR-005-proto-single-source-and-docker-build.md) | Single-Source Protobuf & Container Build-Time Generation | Accepted |
| [ADR-006](ADR-006-lightweight-auth-and-hand-replay.md) | Lightweight Session-Token Auth and File-Backed Hand Replay | Accepted |
| [ADR-007](ADR-007-unified-decision-telemetry-and-pure-ai-agents.md) | Unified AI Decision Telemetry & Pure Non-LLM Agents with Dual Integration | Accepted |
| [ADR-008](ADR-008-jdk21-spring-boot-3-and-virtual-threads.md) | Runtime Upgrade to JDK 21, Spring Boot 3.4, and Optional Virtual Threads | Accepted |
| [ADR-009](ADR-009-observability-and-vt-backpressure.md) | Observability (Actuator + Micrometer Prometheus) and Virtual-Thread Backpressure | Accepted |
| [ADR-010](ADR-010-per-room-virtual-thread-actor.md) | Per-Room Virtual-Thread Queue Actor (`VirtualThreadRoomActor`) | Accepted |
