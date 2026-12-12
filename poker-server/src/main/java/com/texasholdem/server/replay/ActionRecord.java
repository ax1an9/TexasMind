package com.texasholdem.server.replay;

import com.texasholdem.common.protocol.GameResultMessage;

import java.util.List;
import java.util.Map;

public class ActionRecord {
    private String seatId;
    private String agentType;
    private String actionType;
    private int amount;
    private String phase;
    private long timestampMs;
    private String summary;
    private String reasoning;
    private String executionPath;
    private double confidence;
    private long latencyMs;
    private GameResultMessage.MetricsView metrics;
    private List<GameResultMessage.CandidateView> candidates;
    private Map<String, Object> details;

    public String getSeatId() { return seatId; }
    public void setSeatId(String seatId) { this.seatId = seatId; }
    public String getAgentType() { return agentType; }
    public void setAgentType(String agentType) { this.agentType = agentType; }
    public String getActionType() { return actionType; }
    public void setActionType(String actionType) { this.actionType = actionType; }
    public int getAmount() { return amount; }
    public void setAmount(int amount) { this.amount = amount; }
    public String getPhase() { return phase; }
    public void setPhase(String phase) { this.phase = phase; }
    public long getTimestampMs() { return timestampMs; }
    public void setTimestampMs(long timestampMs) { this.timestampMs = timestampMs; }
    public String getSummary() { return summary; }
    public void setSummary(String summary) { this.summary = summary; }
    public String getReasoning() { return reasoning; }
    public void setReasoning(String reasoning) { this.reasoning = reasoning; }
    public String getExecutionPath() { return executionPath; }
    public void setExecutionPath(String executionPath) { this.executionPath = executionPath; }
    public double getConfidence() { return confidence; }
    public void setConfidence(double confidence) { this.confidence = confidence; }
    public long getLatencyMs() { return latencyMs; }
    public void setLatencyMs(long latencyMs) { this.latencyMs = latencyMs; }
    public GameResultMessage.MetricsView getMetrics() { return metrics; }
    public void setMetrics(GameResultMessage.MetricsView metrics) { this.metrics = metrics; }
    public List<GameResultMessage.CandidateView> getCandidates() { return candidates; }
    public void setCandidates(List<GameResultMessage.CandidateView> candidates) { this.candidates = candidates; }
    public Map<String, Object> getDetails() { return details; }
    public void setDetails(Map<String, Object> details) { this.details = details; }
}
