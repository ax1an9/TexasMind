package com.texasholdem.ai;

import java.util.Objects;

/**
 * Represents a candidate action evaluated by an AI agent, along with its
 * strategy probability (or MCTS visit share) and optional expected value.
 */
public final class CandidateAction {
    private final String actionType;
    private final int amount;
    private final double probability;
    private final Double ev;

    public CandidateAction(String actionType, int amount, double probability, Double ev) {
        this.actionType = Objects.requireNonNull(actionType, "actionType");
        this.amount = amount;
        this.probability = Math.max(0.0d, Math.min(1.0d, probability));
        this.ev = ev;
    }

    public String getActionType() {
        return actionType;
    }

    public int getAmount() {
        return amount;
    }

    public double getProbability() {
        return probability;
    }

    public Double getEv() {
        return ev;
    }
}
