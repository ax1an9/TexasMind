package com.texasholdem.ai;

import com.texasholdem.core.model.Action;

/**
 * Wraps a poker {@link Action} with optional AI decision telemetry
 * (reasoning trace, execution path, confidence, and latency).
 */
public final class AgentDecision {
    private final Action action;
    private final String reasoning;
    private final String executionPath;
    private final double confidence;
    private final long latencyMs;

    public AgentDecision(Action action, String reasoning, String executionPath, double confidence, long latencyMs) {
        this.action = action;
        this.reasoning = reasoning;
        this.executionPath = executionPath;
        this.confidence = confidence;
        this.latencyMs = latencyMs;
    }

    public static AgentDecision simple(Action action, long latencyMs) {
        return new AgentDecision(action, null, "simple", 0.0, latencyMs);
    }

    public Action getAction() { return action; }
    public String getReasoning() { return reasoning; }
    public String getExecutionPath() { return executionPath; }
    public double getConfidence() { return confidence; }
    public long getLatencyMs() { return latencyMs; }
}
