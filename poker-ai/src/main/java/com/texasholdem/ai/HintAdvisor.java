package com.texasholdem.ai;

import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;

public final class HintAdvisor {
    private final HandStrengthEstimator estimator = new HandStrengthEstimator();

    public HintResult analyze(GameState state, PlayerState self) {
        HandStrengthEstimator.Estimate estimate = estimator.estimate(state, self);
        double strength = estimate.getStrength();

        int toCall = Math.max(0, state.getCurrentBet() - self.getRoundContribution());
        int totalPot = state.getPot().getTotalPot();
        double potOdds = (toCall > 0) ? (double) toCall / (totalPot + toCall) : 0.0;

        String suggestion;
        String reasoning;
        String simpleReasoning;

        if (toCall == 0) {
            if (strength >= 0.75) {
                suggestion = "RAISE";
                reasoning = buildReasoning(strength, potOdds, "Strong hand; consider raising for value.");
                simpleReasoning = "Strong hand — raise for value.";
            } else if (strength >= 0.50) {
                suggestion = "CHECK";
                reasoning = buildReasoning(strength, potOdds, "Medium strength; check to see the next card.");
                simpleReasoning = "Decent hand — check for now.";
            } else {
                suggestion = "CHECK";
                reasoning = buildReasoning(strength, potOdds, "Weak hand; check for a free card.");
                simpleReasoning = "Weak hand — check is best.";
            }
        } else if (strength < potOdds * 0.7) {
            suggestion = "FOLD";
            reasoning = buildReasoning(strength, potOdds, "Hand strength is below required pot odds; fold.");
            simpleReasoning = "Too weak for the price — fold.";
        } else if (strength >= 0.75) {
            suggestion = "RAISE";
            reasoning = buildReasoning(strength, potOdds, "Strong hand; raise for value.");
            simpleReasoning = "Strong hand — raise for value.";
        } else if (strength >= potOdds) {
            suggestion = "CALL";
            reasoning = buildReasoning(strength, potOdds, "Favorable pot odds; calling is profitable.");
            simpleReasoning = "Good odds — call.";
        } else {
            suggestion = "CALL";
            reasoning = buildReasoning(strength, potOdds, "Marginal spot; pot odds are close enough to call.");
            simpleReasoning = "Marginal spot — calling is reasonable.";
        }

        return new HintResult(suggestion, strength, potOdds, reasoning,
                estimate.getHandRankName(), estimate.getFactors(), simpleReasoning, toCall, totalPot);
    }

    private String buildReasoning(double strength, double potOdds, String advice) {
        return String.format("Strength %.0f%%, pot odds %.0f%%. %s", strength * 100, potOdds * 100, advice);
    }
}
