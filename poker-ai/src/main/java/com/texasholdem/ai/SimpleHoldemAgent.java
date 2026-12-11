package com.texasholdem.ai;

import com.texasholdem.core.model.Action;
import com.texasholdem.core.model.AllInAction;
import com.texasholdem.core.model.BetAction;
import com.texasholdem.core.model.CallAction;
import com.texasholdem.core.model.CheckAction;
import com.texasholdem.core.model.FoldAction;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;
import com.texasholdem.core.model.RaiseAction;

public final class SimpleHoldemAgent implements BuiltinAgent {
    private final HandStrengthEstimator estimator = new HandStrengthEstimator();

    @Override
    public Action decide(GameState state, PlayerState self) {
        double strength = estimator.estimate(state, self).getStrength();
        int toCall = Math.max(0, state.getCurrentBet() - self.getRoundContribution());

        if (self.getChips() <= toCall) {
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
