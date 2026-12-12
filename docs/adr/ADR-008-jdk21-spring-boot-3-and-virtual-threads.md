# ADR-008: Runtime Upgrade to JDK 21, Spring Boot 3.4, and Optional Virtual Threads

- **Status**: Accepted (Branch `feat/jdk21-spring-boot-3`)
- **Date**: 2026-12-12

## Context

TexasMind's `main` branch targets JDK 8 and Spring Boot 2.7.18 (whose OSS support ended in November 2023). While stable, staying on JDK 8 prevents adopting modern Java language features (`sealed` hierarchies, exhaustive `switch` pattern matching, virtual threads) and signals an outdated backend runtime stack.

At the same time, we want to preserve the ability to run fair A/B concurrency benchmarks across:
1. `main` (JDK 8 + Spring Boot 2.7 + platform thread pools)
2. `feat/jdk21-spring-boot-3` with platform thread pools (`poker.virtual-threads.enabled=false`)
3. `feat/jdk21-spring-boot-3` with JDK 21 virtual threads (`poker.virtual-threads.enabled=true`)

## Decision

1. **Runtime & Framework Upgrade**:
   - Upgrade Maven compilation to `--release 21` (`maven.compiler.release=21`), Spring Boot `3.4.5`, Lombok `1.18.36`, Jackson `2.18.3`, and Surefire `3.5.2`.
   - Migrate `javax.annotation.PreDestroy` in `AppConfig` to `jakarta.annotation.PreDestroy`.
   - Retain `javax.annotation-api` strictly in `poker-common` / `poker-ai` because `protoc-gen-grpc-java` emits `@javax.annotation.Generated` on generated gRPC stubs.
   - Upgrade `poker-server/Dockerfile` to `eclipse-temurin:21` and CI workflow to Temurin JDK 21.
2. **Targeted Modern Java Domain Modeling**:
   - Convert `Action` in `poker-core` to `public abstract sealed class Action permits FoldAction, CheckAction, CallAction, BetAction, RaiseAction, AllInAction`.
   - Replace `switch (action.getType())` in `GameEngine.applyAction()` with compiler-checked exhaustive `switch (action)` pattern matching (eliminating the unreachable `default` branch) without breaking any existing callers.
3. **Configurable Virtual Threads for Blocking I/O Executors**:
   - Gate `aiExecutor` and `ioExecutor` behind `poker.virtual-threads.enabled` (default `false`).
   - When enabled, use `Executors.newThreadPerTaskExecutor(Thread.ofVirtual()...)` for blocking gRPC AI calls, MongoDB stats writes, and replay disk I/O.
   - Because `GameRoom` uses `ReentrantLock` (not `synchronized`) and enforces "zero I/O inside `lock`" (ADR-001), virtual threads avoid carrier-thread pinning.

## Consequences

- **Pros**:
  - Modern LTS runtime (JDK 21) and actively supported Spring Boot 3.4 stack.
  - Compiler-enforced exhaustiveness when new `Action` types are added.
  - Zero-friction A/B benchmarking between platform thread pools and virtual threads via a single configuration flag (`--poker.virtual-threads.enabled=true`).
- **Cons / Migration Notes**:
  - Local developers and Docker images must use JDK 21+.
  - `javax.annotation-api` remains a compile dependency for gRPC-generated stubs until `grpc-java` switches to Jakarta annotations by default.
  - Switching `aiExecutor`/`ioExecutor` to unbounded virtual-thread-per-task removes the `LinkedBlockingQueue` backpressure of `ThreadPoolExecutor`; if downstream gRPC/MongoDB saturation occurs under extreme load, concurrency should be bounded via a `Semaphore`.
