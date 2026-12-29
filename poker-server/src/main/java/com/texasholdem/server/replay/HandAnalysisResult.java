package com.texasholdem.server.replay;

import com.texasholdem.common.protocol.GameResultMessage;
import lombok.Data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Response DTO for on-demand AI coach analysis of a saved {@link HandRecord}.
 */
@Data
public class HandAnalysisResult {
    private String sessionId;
    private int handNumber;
    private String targetSeatId;
    private String agentType;
    private double totalEvLossBb;
    private Map<String, Integer> gradeCounts = new LinkedHashMap<>();
    private List<StepAnalysis> steps = new ArrayList<>();

    @Data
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
    }
}
