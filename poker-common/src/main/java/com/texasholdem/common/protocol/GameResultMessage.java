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

    public static class AiDecisionView {
        private String seatId;
        private String actionType;
        private int amount;
        private String phase;
        private String executionPath;
        private double confidence;
        private long latencyMs;
        private String reasoning;

        public String getSeatId() { return seatId; }
        public void setSeatId(String seatId) { this.seatId = seatId; }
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
        public String getReasoning() { return reasoning; }
        public void setReasoning(String reasoning) { this.reasoning = reasoning; }
    }
}
