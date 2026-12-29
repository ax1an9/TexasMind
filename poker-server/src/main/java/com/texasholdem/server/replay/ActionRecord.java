package com.texasholdem.server.replay;

import com.texasholdem.common.protocol.GameResultMessage;
import lombok.Data;

import java.util.List;
import java.util.Map;

@Data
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
}
