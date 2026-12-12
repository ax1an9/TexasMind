package com.texasholdem.ai;

/**
 * Quantitative metrics produced by an AI agent during a decision.
 * All fields are nullable so each algorithm populates only the metrics it actually computes.
 */
public final class DecisionMetrics {
    private final Double equity;
    private final Double potOdds;
    private final Double ev;
    private final Integer simulations;

    public DecisionMetrics(Double equity, Double potOdds, Double ev, Integer simulations) {
        this.equity = equity;
        this.potOdds = potOdds;
        this.ev = ev;
        this.simulations = simulations;
    }

    public static DecisionMetrics of(Double equity, Double potOdds, Double ev, Integer simulations) {
        return new DecisionMetrics(equity, potOdds, ev, simulations);
    }

    public Double getEquity() {
        return equity;
    }

    public Double getPotOdds() {
        return potOdds;
    }

    public Double getEv() {
        return ev;
    }

    public Integer getSimulations() {
        return simulations;
    }

    public boolean isEmpty() {
        return equity == null && potOdds == null && ev == null && simulations == null;
    }
}
