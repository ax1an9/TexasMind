package com.texasholdem.core.model;

import java.util.Objects;

public abstract sealed class Action
        permits FoldAction, CheckAction, CallAction, BetAction, RaiseAction, AllInAction {
    private final String playerId;
    private final ActionType type;
    private final int amount;
    private GamePhase phase;

    protected Action(String playerId, ActionType type, int amount) {
        this.playerId = Objects.requireNonNull(playerId, "playerId");
        this.type = Objects.requireNonNull(type, "type");
        this.amount = amount;
    }

    public String getPlayerId() {
        return playerId;
    }

    public ActionType getType() {
        return type;
    }

    public int getAmount() {
        return amount;
    }

    public GamePhase getPhase() {
        return phase;
    }

    public void setPhase(GamePhase phase) {
        this.phase = phase;
    }
}
