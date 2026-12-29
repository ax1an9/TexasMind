package com.texasholdem.ai.grpc;

import com.texasholdem.ai.AgentDecision;
import com.texasholdem.ai.BuiltinAgent;
import com.texasholdem.core.model.*;
import io.grpc.ManagedChannel;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import poker_agent.PokerAgentGrpc;
import poker_agent.PokerAgentOuterClass;

import java.util.concurrent.TimeUnit;

/**
 * A {@link BuiltinAgent} that delegates decisions to a remote Python gRPC agent.
 * Falls back to a local agent (or fold) on timeout or error.
 */
public class GrpcAgentBridge implements BuiltinAgent {

    private static final Logger log = LoggerFactory.getLogger(GrpcAgentBridge.class);
    private static final String DEFAULT_GAME_ID = "default";

    private final GrpcAgentConfig config;
    private final ManagedChannel channel;
    private final PokerAgentGrpc.PokerAgentBlockingStub baseStub;

    public GrpcAgentBridge(GrpcAgentConfig config, ManagedChannel channel) {
        this.config = config;
        this.channel = channel;
        this.baseStub = PokerAgentGrpc.newBlockingStub(channel);
    }

    @Override
    public Action decide(GameState state, PlayerState self) {
        return decide(DEFAULT_GAME_ID, state, self);
    }

    @Override
    public Action decide(String gameId, GameState state, PlayerState self) {
        return decideWithMeta(gameId, state, self).getAction();
    }

    @Override
    public AgentDecision decideWithMeta(String gameId, GameState state, PlayerState self) {
        String effectiveGameId = (gameId != null && !gameId.trim().isEmpty()) ? gameId : DEFAULT_GAME_ID;
        long t0 = System.currentTimeMillis();
        try {
            PokerAgentOuterClass.DecisionRequest request =
                    ProtoAdapter.buildDecisionRequest(effectiveGameId, state, self, config.getTimeoutMs());
            PokerAgentGrpc.PokerAgentBlockingStub callStub =
                    baseStub.withDeadlineAfter(config.getTimeoutMs(), TimeUnit.MILLISECONDS);
            PokerAgentOuterClass.ActionResponse response = callStub.makeDecision(request);
            long latency = response.getDecisionLatencyMs() > 0
                    ? response.getDecisionLatencyMs()
                    : (System.currentTimeMillis() - t0);

            log.info("[REACT] game={} seat={} -> {} {} (path={}, confidence={}, latency={}ms)",
                    effectiveGameId,
                    self.getSeatId(),
                    response.getActionType(),
                    response.getAmount(),
                    response.getExecutionPath(),
                    response.getConfidence(),
                    latency);
            if (!response.getReasoning().isEmpty()) {
                log.info("[REACT] reasoning: {}", response.getReasoning());
            }
            if (log.isDebugEnabled() && !response.getRawOutput().isEmpty()) {
                log.debug("[REACT] raw_output:\n{}", response.getRawOutput());
            }

            Action action = toAction(response, self.getSeatId());
            if (!isActionLegal(state, self, action)) {
                log.warn("[REACT] illegal action {} {} from remote agent for game={}, using fallback",
                        action.getType(), action.getAmount(), effectiveGameId);
                return AgentDecision.builder(fallback(state, self), "react")
                        .executionPath("fallback")
                        .summary("Remote agent returned illegal action; used local fallback.")
                        .reasoning("Remote agent returned illegal action; used local fallback.")
                        .confidence(0.0)
                        .latencyMs(latency)
                        .detail("fallback", Boolean.TRUE)
                        .build();
            }
            String path = response.getExecutionPath().isEmpty() ? "grpc" : response.getExecutionPath();
            String reasoning = response.getReasoning().isEmpty() ? null : response.getReasoning();
            return AgentDecision.builder(action, "react")
                    .executionPath(path)
                    .summary(reasoning)
                    .reasoning(reasoning)
                    .confidence(response.getConfidence())
                    .latencyMs(latency)
                    .detail("executionPath", path)
                    .build();
        } catch (StatusRuntimeException e) {
            log.warn("[REACT] gRPC call failed for game={}, using fallback: {}", effectiveGameId, e.getMessage());
            return AgentDecision.builder(fallback(state, self), "react")
                    .executionPath("fallback")
                    .summary("gRPC unavailable; used local heuristic fallback.")
                    .reasoning("gRPC unavailable; used local heuristic fallback.")
                    .confidence(0.0)
                    .latencyMs(System.currentTimeMillis() - t0)
                    .detail("fallback", Boolean.TRUE)
                    .build();
        } catch (Exception e) {
            log.warn("[REACT] unexpected error for game={}, using fallback: {}", effectiveGameId, e.getMessage());
            return AgentDecision.builder(fallback(state, self), "react")
                    .executionPath("fallback")
                    .summary("Unexpected error; used local heuristic fallback.")
                    .reasoning("Unexpected error; used local heuristic fallback.")
                    .confidence(0.0)
                    .latencyMs(System.currentTimeMillis() - t0)
                    .detail("fallback", Boolean.TRUE)
                    .build();
        }
    }

    private Action toAction(PokerAgentOuterClass.ActionResponse response, String playerId) {
        switch (response.getActionType()) {
            case FOLD:
                return new FoldAction(playerId);
            case CHECK:
                return new CheckAction(playerId);
            case CALL:
                return new CallAction(playerId);
            case BET:
                return new BetAction(playerId, response.getAmount());
            case RAISE:
                return new RaiseAction(playerId, response.getAmount());
            case ALL_IN:
                return new AllInAction(playerId);
            default:
                return new FoldAction(playerId);
        }
    }

    private boolean isActionLegal(GameState state, PlayerState self, Action action) {
        if (action == null || state == null || self == null) {
            return false;
        }
        int toCall = Math.max(0, state.getCurrentBet() - self.getRoundContribution());
        int maxTarget = self.getRoundContribution() + self.getChips();
        int minBet = Math.max(1, state.getBigBlind());
        switch (action.getType()) {
            case FOLD:
                return self.getChips() > 0;
            case ALL_IN:
                return self.getChips() > 0 && (self.canReopenRaise() || maxTarget <= state.getCurrentBet());
            case CHECK:
                return toCall == 0;
            case CALL:
                return toCall > 0 && self.getChips() > 0;
            case BET:
                return state.getCurrentBet() == 0
                        && action.getAmount() > 0
                        && (action.getAmount() >= minBet || action.getAmount() >= self.getChips());
            case RAISE:
                if (!self.canReopenRaise() || state.getCurrentBet() <= 0 || self.getChips() <= toCall) {
                    return false;
                }
                int minRaiseTo = state.getCurrentBet() + Math.max(1, state.getMinRaiseIncrement());
                return action.getAmount() > state.getCurrentBet()
                        && (action.getAmount() >= minRaiseTo || action.getAmount() >= maxTarget);
            default:
                return false;
        }
    }

    private Action fallback(GameState state, PlayerState self) {
        if (config.getFallbackAgent() != null) {
            return config.getFallbackAgent().decide(state, self);
        }
        if (self != null && state != null && self.getRoundContribution() == state.getCurrentBet()) {
            return new CheckAction(self.getSeatId());
        }
        return new FoldAction(self.getSeatId());
    }

    public void shutdown() {
        if (channel != null && !channel.isShutdown()) {
            channel.shutdown();
            try {
                if (!channel.awaitTermination(5, TimeUnit.SECONDS)) {
                    channel.shutdownNow();
                }
            } catch (InterruptedException e) {
                channel.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }
}
