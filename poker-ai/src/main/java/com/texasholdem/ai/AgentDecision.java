package com.texasholdem.ai;

import com.texasholdem.core.model.Action;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Unified AI decision telemetry envelope (v2) wrapping a poker {@link Action}.
 * Supports both classic game-theoretic/search algorithms (metrics, candidate
 * probability distributions, algorithm-specific details) and LLM ReAct agents
 * (natural-language reasoning trace), while remaining backward-compatible with v1.
 */
public final class AgentDecision {
    private final Action action;
    private final String agentType;
    private final String summary;
    private final String reasoning;
    private final String executionPath;
    private final double confidence;
    private final long latencyMs;
    private final DecisionMetrics metrics;
    private final List<CandidateAction> candidates;
    private final Map<String, Object> details;

    public AgentDecision(Action action, String reasoning, String executionPath, double confidence, long latencyMs) {
        this(action, executionPath != null ? executionPath : "unknown", reasoning, reasoning,
                executionPath, confidence, latencyMs, null,
                Collections.<CandidateAction>emptyList(), Collections.<String, Object>emptyMap());
    }

    private AgentDecision(Action action, String agentType, String summary, String reasoning,
                          String executionPath, double confidence, long latencyMs,
                          DecisionMetrics metrics, List<CandidateAction> candidates,
                          Map<String, Object> details) {
        this.action = action;
        this.agentType = agentType;
        this.summary = summary != null ? summary : reasoning;
        this.reasoning = reasoning != null ? reasoning : summary;
        this.executionPath = executionPath != null ? executionPath : agentType;
        this.confidence = confidence;
        this.latencyMs = latencyMs;
        this.metrics = (metrics != null && !metrics.isEmpty()) ? metrics : null;
        this.candidates = candidates != null
                ? Collections.unmodifiableList(new ArrayList<CandidateAction>(candidates))
                : Collections.<CandidateAction>emptyList();
        this.details = details != null
                ? Collections.unmodifiableMap(new LinkedHashMap<String, Object>(details))
                : Collections.<String, Object>emptyMap();
    }

    public static AgentDecision simple(Action action, long latencyMs) {
        return builder(action, "simple")
                .executionPath("simple")
                .latencyMs(latencyMs)
                .build();
    }

    public static Builder builder(Action action, String agentType) {
        return new Builder(action, agentType);
    }

    public Action getAction() { return action; }
    public String getAgentType() { return agentType; }
    public String getSummary() { return summary; }
    public String getReasoning() { return reasoning; }
    public String getExecutionPath() { return executionPath; }
    public double getConfidence() { return confidence; }
    public long getLatencyMs() { return latencyMs; }
    public DecisionMetrics getMetrics() { return metrics; }
    public List<CandidateAction> getCandidates() { return candidates; }
    public Map<String, Object> getDetails() { return details; }

    public static final class Builder {
        private final Action action;
        private final String agentType;
        private String summary;
        private String reasoning;
        private String executionPath;
        private double confidence;
        private long latencyMs;
        private DecisionMetrics metrics;
        private final List<CandidateAction> candidates = new ArrayList<CandidateAction>();
        private final Map<String, Object> details = new LinkedHashMap<String, Object>();

        private Builder(Action action, String agentType) {
            this.action = action;
            this.agentType = agentType;
            this.executionPath = agentType;
        }

        public Builder summary(String summary) {
            this.summary = summary;
            return this;
        }

        public Builder reasoning(String reasoning) {
            this.reasoning = reasoning;
            return this;
        }

        public Builder executionPath(String executionPath) {
            this.executionPath = executionPath;
            return this;
        }

        public Builder confidence(double confidence) {
            this.confidence = confidence;
            return this;
        }

        public Builder latencyMs(long latencyMs) {
            this.latencyMs = latencyMs;
            return this;
        }

        public Builder metrics(DecisionMetrics metrics) {
            this.metrics = metrics;
            return this;
        }

        public Builder metrics(Double equity, Double potOdds, Double ev, Integer simulations) {
            this.metrics = new DecisionMetrics(equity, potOdds, ev, simulations);
            return this;
        }

        public Builder addCandidate(CandidateAction candidate) {
            if (candidate != null) {
                this.candidates.add(candidate);
            }
            return this;
        }

        public Builder candidates(List<CandidateAction> list) {
            this.candidates.clear();
            if (list != null) {
                this.candidates.addAll(list);
            }
            return this;
        }

        public Builder detail(String key, Object value) {
            if (key != null && value != null) {
                this.details.put(key, value);
            }
            return this;
        }

        public Builder details(Map<String, Object> map) {
            if (map != null) {
                this.details.putAll(map);
            }
            return this;
        }

        public AgentDecision build() {
            return new AgentDecision(action, agentType, summary, reasoning, executionPath,
                    confidence, latencyMs, metrics, candidates, details);
        }
    }
}
