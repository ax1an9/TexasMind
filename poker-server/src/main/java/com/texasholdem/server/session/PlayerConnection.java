package com.texasholdem.server.session;

public record PlayerConnection(String userId, boolean aiAgent, String agentType) {
    public PlayerConnection(String userId, String seatId, boolean aiAgent) {
        this(userId, aiAgent, null);
    }

    public PlayerConnection(String userId, String seatId, boolean aiAgent, String agentType) {
        this(userId, aiAgent, agentType);
    }

    public String getUserId() { return userId; }
    public String getSeatId() { return userId; }
    public boolean isAiAgent() { return aiAgent; }
    public String getAgentType() { return agentType; }
}
