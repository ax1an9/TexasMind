package com.texasholdem.server.replay;

import com.texasholdem.common.protocol.GameResultMessage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Response DTO for on-demand AI coach analysis of a saved {@link HandRecord}.
 */
public class HandAnalysisResult {
    private String sessionId;
    private int handNumber;
    private String targetSeatId;
    private String agentType;
    private double totalEvLossBb;
    private Map<String, Integer> gradeCounts = new LinkedHashMap<>();
    private List<StepAnalysis> steps = new ArrayList<>();

    public String getSessionId() { return sessionId; }
    public void setSessionId(String sessionId) { this.sessionId = sessionId; }
    public int getHandNumber() { return handNumber; }
    public void setHandNumber(int handNumber) { this.handNumber = handNumber; }
    public String getTargetSeatId() { return targetSeatId; }
    public void setTargetSeatId(String targetSeatId) { this.targetSeatId = targetSeatId; }
    public String getAgentType() { return agentType; }
    public void setAgentType(String agentType) { this.agentType = agentType; }
    public double getTotalEvLossBb() { return totalEvLossBb; }
    public void setTotalEvLossBb(double totalEvLossBb) { this.totalEvLossBb = totalEvLossBb; }
    public Map<String, Integer> getGradeCounts() { return gradeCounts; }
    public void setGradeCounts(Map<String, Integer> gradeCounts) { this.gradeCounts = gradeCounts; }
    public List<StepAnalysis> getSteps() { return steps; }
    public void setSteps(List<StepAnalysis> steps) { this.steps = steps; }

    public static class StepAnalysis {
        /** 1-based action index matching Replay.jsx stepIndex (actions[stepIndex - 1]). */
        private int stepIndex;
        private String seatId;
        private String phase;
        private String actualActionType;
        private int actualAmount;
        private String recommendedActionType;
        private int recommendedAmount;
        /** BEST | GOOD | INACCURACY | MISTAKE */
        private String grade;
        private Double evLossBb;
        private Double actualActionProb;
        private GameResultMessage.AiDecisionView aiRecommendation;

        public int getStepIndex() { return stepIndex; }
        public void setStepIndex(int stepIndex) { this.stepIndex = stepIndex; }
        public String getSeatId() { return seatId; }
        public void setSeatId(String seatId) { this.seatId = seatId; }
        public String getPhase() { return phase; }
        public void setPhase(String phase) { this.phase = phase; }
        public String getActualActionType() { return actualActionType; }
        public void setActualActionType(String actualActionType) { this.actualActionType = actualActionType; }
        public int getActualAmount() { return actualAmount; }
        public void setActualAmount(int actualAmount) { this.actualAmount = actualAmount; }
        public String getRecommendedActionType() { return recommendedActionType; }
        public void setRecommendedActionType(String recommendedActionType) { this.recommendedActionType = recommendedActionType; }
        public int getRecommendedAmount() { return recommendedAmount; }
        public void setRecommendedAmount(int recommendedAmount) { this.recommendedAmount = recommendedAmount; }
        public String getGrade() { return grade; }
        public void setGrade(String grade) { this.grade = grade; }
        public Double getEvLossBb() { return evLossBb; }
        public void setEvLossBb(Double evLossBb) { this.evLossBb = evLossBb; }
        public Double getActualActionProb() { return actualActionProb; }
        public void setActualActionProb(Double actualActionProb) { this.actualActionProb = actualActionProb; }
        public GameResultMessage.AiDecisionView getAiRecommendation() { return aiRecommendation; }
        public void setAiRecommendation(GameResultMessage.AiDecisionView aiRecommendation) { this.aiRecommendation = aiRecommendation; }
    }
}
