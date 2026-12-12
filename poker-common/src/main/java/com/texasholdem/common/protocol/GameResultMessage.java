package com.texasholdem.common.protocol;

import java.util.List;
import java.util.Map;

public class GameResultMessage extends ServerMessage {
    private String gameId;
    private String winnerSeatId;
    private int potAmount;
    private String handRank;
    private Map<String, Integer> chipChanges;
    private List<AiDecisionView> aiDecisions;

    public GameResultMessage() {
        super("GAME_RESULT");
    }

    public String getGameId() { return gameId; }
    public void setGameId(String gameId) { this.gameId = gameId; }
    public String getWinnerSeatId() { return winnerSeatId; }
    public void setWinnerSeatId(String winnerSeatId) { this.winnerSeatId = winnerSeatId; }
    public int getPotAmount() { return potAmount; }
    public void setPotAmount(int potAmount) { this.potAmount = potAmount; }
    public String getHandRank() { return handRank; }
    public void setHandRank(String handRank) { this.handRank = handRank; }
    public Map<String, Integer> getChipChanges() { return chipChanges; }
    public void setChipChanges(Map<String, Integer> chipChanges) { this.chipChanges = chipChanges; }
    public List<AiDecisionView> getAiDecisions() { return aiDecisions; }
    public void setAiDecisions(List<AiDecisionView> aiDecisions) { this.aiDecisions = aiDecisions; }

    public static class MetricsView {
        private Double equity;
        private Double potOdds;
        private Double ev;
        private Integer simulations;

        public Double getEquity() { return equity; }
        public void setEquity(Double equity) { this.equity = equity; }
        public Double getPotOdds() { return potOdds; }
        public void setPotOdds(Double potOdds) { this.potOdds = potOdds; }
        public Double getEv() { return ev; }
        public void setEv(Double ev) { this.ev = ev; }
        public Integer getSimulations() { return simulations; }
        public void setSimulations(Integer simulations) { this.simulations = simulations; }
    }

    public static class CandidateView {
        private String actionType;
        private int amount;
        private double probability;
        private Double ev;

        public String getActionType() { return actionType; }
        public void setActionType(String actionType) { this.actionType = actionType; }
        public int getAmount() { return amount; }
        public void setAmount(int amount) { this.amount = amount; }
        public double getProbability() { return probability; }
        public void setProbability(double probability) { this.probability = probability; }
        public Double getEv() { return ev; }
        public void setEv(Double ev) { this.ev = ev; }
    }

    public static class AiDecisionView {
        private String seatId;
        private String agentType;
        private String actionType;
        private int amount;
        private String phase;
        private String executionPath;
        private double confidence;
        private long latencyMs;
        private String summary;
        private String reasoning;
        private MetricsView metrics;
        private List<CandidateView> candidates;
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
        public String getExecutionPath() { return executionPath; }
        public void setExecutionPath(String executionPath) { this.executionPath = executionPath; }
        public double getConfidence() { return confidence; }
        public void setConfidence(double confidence) { this.confidence = confidence; }
        public long getLatencyMs() { return latencyMs; }
        public void setLatencyMs(long latencyMs) { this.latencyMs = latencyMs; }
        public String getSummary() { return summary; }
        public void setSummary(String summary) { this.summary = summary; }
        public String getReasoning() { return reasoning; }
        public void setReasoning(String reasoning) { this.reasoning = reasoning; }
        public MetricsView getMetrics() { return metrics; }
        public void setMetrics(MetricsView metrics) { this.metrics = metrics; }
        public List<CandidateView> getCandidates() { return candidates; }
        public void setCandidates(List<CandidateView> candidates) { this.candidates = candidates; }
        public Map<String, Object> getDetails() { return details; }
        public void setDetails(Map<String, Object> details) { this.details = details; }
    }
}
