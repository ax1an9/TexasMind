package com.texasholdem.ai;

import com.texasholdem.ai.algo.LegalActionGenerator;
import com.texasholdem.core.model.Action;
import com.texasholdem.core.model.AllInAction;
import com.texasholdem.core.model.BetAction;
import com.texasholdem.core.model.CallAction;
import com.texasholdem.core.model.CheckAction;
import com.texasholdem.core.model.FoldAction;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;
import com.texasholdem.core.model.RaiseAction;

import java.util.Locale;

public final class SimpleHoldemAgent implements BuiltinAgent {
    public static final String AGENT_TYPE = "simple";

    private final HandStrengthEstimator estimator = new HandStrengthEstimator();

    @Override
    public Action decide(GameState state, PlayerState self) {
        return decideInternal(state, self, estimator.estimate(state, self));
    }

    @Override
    public AgentDecision decideWithMeta(String gameId, GameState state, PlayerState self) {
        long t0 = System.currentTimeMillis();
        HandStrengthEstimator.Estimate est = estimator.estimate(state, self);
        Action action = decideInternal(state, self, est);
        double potOdds = LegalActionGenerator.computePotOdds(state, self);
        long latency = System.currentTimeMillis() - t0;

        String summary = String.format(Locale.US,
                "Heuristic strength %.0f%% (%s) vs pot odds %.0f%% -> %s",
                est.getStrength() * 100.0d, est.getHandRankName(),
                potOdds * 100.0d, LegalActionGenerator.describeAction(action));

        return AgentDecision.builder(action, AGENT_TYPE)
                .executionPath(AGENT_TYPE)
                .summary(summary)
                .reasoning(summary)
                .confidence(Math.round(est.getStrength() * 10000.0d) / 10000.0d)
                .latencyMs(latency)
                .metrics(Math.round(est.getStrength() * 10000.0d) / 10000.0d,
                        Math.round(potOdds * 10000.0d) / 10000.0d,
                        null, null)
                .addCandidate(new CandidateAction(action.getType().name(), action.getAmount(), 1.0d, null))
                .detail("handRank", est.getHandRankName())
                .build();
    }

    private Action decideInternal(GameState state, PlayerState self, HandStrengthEstimator.Estimate est) {
        double strength = est.getStrength();
        int toCall = Math.max(0, state.getCurrentBet() - self.getRoundContribution());

        if (self.getChips() <= toCall) {
            if (toCall > 0 && strength < 0.28d) {
                return new FoldAction(self.getSeatId());
            }
            return new AllInAction(self.getSeatId());
        }

        if (toCall == 0) {
            if (strength >= 0.75d && self.getChips() > 0) {
                int minBet = Math.max(1, state.getBigBlind() > 0 ? state.getBigBlind() : 4);
                int betSize = Math.min(Math.max(minBet, state.getCurrentBet() == 0 ? minBet * 2 : state.getCurrentBet() * 2),
                        self.getChips());
                return state.getCurrentBet() == 0 ? new BetAction(self.getSeatId(), betSize)
                        : new RaiseAction(self.getSeatId(), self.getRoundContribution() + betSize);
            }
            return new CheckAction(self.getSeatId());
        }

        if (strength < 0.28d) {
            return new FoldAction(self.getSeatId());
        }
        if (strength < 0.58d) {
            return new CallAction(self.getSeatId());
        }

        int minIncrement = Math.max(1, state.getMinRaiseIncrement());
        int maxTarget = self.getRoundContribution() + self.getChips();
        int raiseTo = Math.min(state.getCurrentBet() + Math.max(minIncrement, state.getCurrentBet()), maxTarget);
        if (raiseTo <= state.getCurrentBet()) {
            return new CallAction(self.getSeatId());
        }
        return state.getCurrentBet() == 0 ? new BetAction(self.getSeatId(), raiseTo)
                : new RaiseAction(self.getSeatId(), raiseTo);
    }
}
