# ADR-007: Unified AI Decision Telemetry & Pure Non-LLM Agents with Dual Integration

- **Status**: Accepted
- **Date**: 2026-12-12

## Context

TexasMind initially supported only two bot implementations (`SimpleHoldemAgent` and the Python gRPC `ReAct` LLM agent), with flat v1 decision telemetry (`reasoning`, `executionPath`, `confidence`, `latencyMs`).

To expand TexasMind into a credible poker AI benchmark and playable multi-algorithm platform, we need:
1. A **unified decision telemetry schema** that natively represents both classic game-theoretic/search algorithms (equity, pot odds, EV, simulation count, mixed-strategy candidate probability distributions) and LLM ReAct reasoning traces, across settlement broadcasts, hand replays, and frontend visualization.
2. **Multiple non-LLM poker algorithms** (`MonteCarloAgent`, `IsMctsAgent`, `MccfrAgent`) that remain strictly **pure domain strategies** with **zero coupling to opponent data exploitation** (no MongoDB, no `PlayerProfile`, no HUD stats).
3. **Dual usability**: every algorithm must plug seamlessly into live `GameRoom` matches AND run headless against `poker-core`'s `GameEngine` for reproducible `BB/100` benchmark experiments.

## Decision

### 1. Unified v2 Decision Telemetry Schema
- Evolve `AgentDecision` in `poker-ai` with immutable `DecisionMetrics` (`equity`, `potOdds`, `ev`, `simulations`), `CandidateAction` (`actionType`, `amount`, `probability`, `ev`), `agentType`, `summary`, and `details` (`Map<String, Object>`), while keeping all v1 constructors/getters backward-compatible.
- Mirror optional v2 fields in `GameResultMessage.AiDecisionView` (`poker-common`) and `ActionRecord` (`poker-server`) via a shared `DecisionTelemetryMapper`.
- Preserve the **mid-hand fairness invariant**: AI telemetry is never sent to human players during an active hand; it was initially revealed at `SETTLED` and in `Replay`, and tightened in 2026-12-29 (see Follow-up below) to be **Replay-only**.

### 2. Pure Non-LLM Algorithms & Hidden-Information Fairness
- Implement all non-LLM algorithms under `poker-ai` (`com.texasholdem.ai.algo`) depending exclusively on `poker-core`:
  - `MonteCarloAgent` (`monte_carlo`): Chen/Sklansky preflop chart + postflop Monte Carlo equity rollouts + EV-based softmax mixed strategy.
  - `IsMctsAgent` (`mcts`): Determinized Information-Set MCTS using `GameEngine.applyAction(...)` rollouts under a strict latency budget.
  - `MccfrAgent` (`mccfr`): External-Sampling MCCFR self-play blueprint (`MccfrTrainer` + immutable `MccfrBlueprint`) with hand-strength & betting-sequence abstraction, outputting true Nash-approximate mixed strategies.
  - Upgraded `SimpleHoldemAgent` (`simple`): emits unified v2 telemetry.
- Introduce `GameStateSanitizer.sanitize(state, viewerSeatId)` to strip opponent hole cards and remaining deck before invoking any agent, guaranteeing hidden-information fairness at runtime.
- Prohibit any dependency on `poker-server`, MongoDB, or opponent HUD stats inside `poker-ai`.

### 3. Dual Integration (`AgentRegistry` + `AgentArena`)
- **Live Server**: Inject `AgentRegistry` (`Map<String, BuiltinAgent>`) from `AppConfig` into `RoomManager` and `GameRoom`. Pre-warm a lightweight in-memory `MccfrBlueprint` on startup (~15,000 iterations, < 2s, no large committed binary artifacts). Expose all registered agents in the web waiting room selector and render unified `DecisionTraceCard` probability bars in settlement & replay views.
- **Headless Core Experiments**: Provide `AgentArena` and `ArenaCli` in `poker-ai` (invocable via `make arena`) to run seeded 2-player Duplicate Deal or multi-way matchups directly on `poker-core`'s `GameEngine`, asserting chip conservation on every hand and reporting `BB/100` with 95% confidence intervals and latency percentiles.

## Consequences

- **Pros**:
  - Clean module DAG preserved (`poker-web -> poker-server -> poker-ai -> poker-core`).
  - Zero risk of data-exploitation coupling or hidden-card leakage in algorithms.
  - Fast iteration & quantitative benchmarking via `make arena` without starting Spring, MongoDB, or Docker.
  - Backward-compatible with existing replay JSON files and v1 consumers.
- **Trade-offs**:
  - In-memory MCCFR startup pre-warming adds ~1 second to Spring Boot startup (configurable via `agent.mccfr.iterations`), in exchange for keeping the repository free of large binary blueprint files.
  - `IsMctsAgent` uses a 150ms live time budget to stay responsive in online rooms, trading search depth for predictable UX latency.

## Follow-up Tightening (2026-12-29)

- **Replay-Only AI Reasoning**: Removed in-game settlement broadcast (`GameResultMessage.aiDecisions`) and `Game.jsx` settlement AI review display so active table sessions never expose opponent AI telemetry. Complete v2 telemetry (`intent`, board/algorithm `details`, `confidence`, `fallback`, `metrics`, `candidates`, and expandable full `reasoning`) is persisted exclusively via `ReplayRecorder` and rendered in `Replay.jsx` / `DecisionTraceCard.jsx` (with blind-review auto-hide).
