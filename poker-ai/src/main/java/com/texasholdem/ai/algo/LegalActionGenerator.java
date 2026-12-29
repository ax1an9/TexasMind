package com.texasholdem.ai.algo;

import com.texasholdem.core.model.Action;
import com.texasholdem.core.model.AllInAction;
import com.texasholdem.core.model.BetAction;
import com.texasholdem.core.model.CallAction;
import com.texasholdem.core.model.CheckAction;
import com.texasholdem.core.model.FoldAction;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;
import com.texasholdem.core.model.RaiseAction;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Generates canonical, strictly rule-legal discrete action sets for any {@link GameState}
 * and acting {@link PlayerState}. Respects big-blind minimums, {@code minRaiseIncrement},
 * and short-stack all-in boundaries so downstream algorithms never emit illegal actions.
 */
public final class LegalActionGenerator {
    private LegalActionGenerator() {
    }

    /**
     * Generates the standard discrete action abstraction:
     * FOLD (when facing a bet), CHECK/CALL, ~0.5x pot bet/raise, ~1.0x pot bet/raise, and ALL_IN.
     */
    public static List<Action> generate(GameState state, PlayerState self) {
        return generate(state, self, new double[]{0.5d, 1.0d});
    }

    /**
     * Generates a street- and board-texture-aware discrete action set
     * (e.g., 0.33x / 0.75x on dry boards, 0.5x / 1.0x on wet boards, 0.33x / 0.75x / 1.25x on river).
     */
    public static List<Action> generateDynamic(GameState state, PlayerState self) {
        BoardTextureAnalyzer.Analysis analysis = BoardTextureAnalyzer.analyze(
                self.getHoleCards(), state.getBoard(), state.getPhase());
        double[] fracs = BoardTextureAnalyzer.recommendedPotFractions(state.getPhase(), analysis.getTexture());
        return generate(state, self, fracs);
    }

    public static final int DEFAULT_BIG_BLIND = 10;

    /**
     * Canonical rule-legal action bounds for a given state and acting player.
     */
    public record ActionBounds(
            int currentBet,
            int toCall,
            int chips,
            int pot,
            int bigBlind,
            int minIncrement,
            int maxTarget,
            boolean canBet,
            int minBet,
            boolean canRaise,
            int minRaiseTarget
    ) {}

    public static ActionBounds computeBounds(GameState state, PlayerState self) {
        int currentBet = state.getCurrentBet();
        int toCall = Math.max(0, currentBet - self.getRoundContribution());
        int chips = self.getChips();
        int maxTarget = self.getRoundContribution() + chips;
        int pot = Math.max(1, state.getPot() != null ? state.getPot().getTotalPot() : 0);
        int bigBlind = Math.max(1, state.getBigBlind() > 0 ? state.getBigBlind() : DEFAULT_BIG_BLIND);
        int minIncrement = Math.max(1, state.getMinRaiseIncrement() > 0 ? state.getMinRaiseIncrement() : bigBlind);
        boolean canBet = currentBet == 0 && chips > 0;
        int minBet = canBet ? Math.min(bigBlind, chips) : 0;
        boolean canRaise = self.canReopenRaise() && currentBet > 0 && chips > toCall && maxTarget > currentBet;
        int minRaiseTarget = canRaise ? Math.min(currentBet + minIncrement, maxTarget) : 0;
        return new ActionBounds(currentBet, toCall, chips, pot, bigBlind, minIncrement, maxTarget,
                canBet, minBet, canRaise, minRaiseTarget);
    }

    /**
     * Generates a compact discrete action abstraction with custom pot-fraction bet/raise sizes.
     */
    public static List<Action> generate(GameState state, PlayerState self, double[] potFractions) {
        String seatId = self.getSeatId();
        ActionBounds bounds = computeBounds(state, self);

        Map<String, Action> unique = new LinkedHashMap<String, Action>();

        if (bounds.toCall() > 0) {
            unique.put("FOLD:0", new FoldAction(seatId));
            if (bounds.chips() <= bounds.toCall()) {
                unique.put("ALL_IN:0", new AllInAction(seatId));
                return new ArrayList<Action>(unique.values());
            }
            unique.put("CALL:0", new CallAction(seatId));
            if (!self.canReopenRaise()) {
                return new ArrayList<Action>(unique.values());
            }
        } else {
            unique.put("CHECK:0", new CheckAction(seatId));
            if (bounds.chips() <= 0 || !self.canReopenRaise()) {
                return new ArrayList<Action>(unique.values());
            }
        }

        if (potFractions != null) {
            for (double frac : potFractions) {
                Action sized = buildSizedAggressiveAction(seatId, bounds, frac);
                if (sized != null) {
                    String key = sized.getType().name() + ":" + sized.getAmount();
                    unique.put(key, sized);
                }
            }
        }

        if (bounds.chips() > 0 && (self.canReopenRaise() || bounds.maxTarget() <= bounds.currentBet())) {
            unique.put("ALL_IN:0", new AllInAction(seatId));
        }

        return new ArrayList<Action>(unique.values());
    }

    public static Action buildSizedAggressiveAction(String seatId, ActionBounds bounds, double potFraction) {
        int minInc = Math.max(bounds.bigBlind(), bounds.minIncrement());
        if (bounds.currentBet() == 0) {
            int rawBet = (int) Math.round(bounds.pot() * potFraction);
            int betAmount = Math.max(bounds.bigBlind(), rawBet);
            if (betAmount >= bounds.maxTarget()) {
                return null; // covered by ALL_IN
            }
            return new BetAction(seatId, betAmount);
        } else {
            if (!bounds.canRaise()) {
                return null;
            }
            int minRaiseTarget = bounds.currentBet() + minInc;
            if (bounds.maxTarget() <= bounds.currentBet() || minRaiseTarget >= bounds.maxTarget()) {
                return null; // only ALL_IN can raise
            }
            int effectivePot = bounds.pot() + bounds.toCall();
            int desiredTarget = bounds.currentBet() + Math.max(minInc, (int) Math.round(effectivePot * potFraction));
            int target = Math.max(minRaiseTarget, Math.min(desiredTarget, bounds.maxTarget()));
            if (target >= bounds.maxTarget()) {
                return null; // covered by ALL_IN
            }
            return new RaiseAction(seatId, target);
        }
    }

    public static double computePotOdds(GameState state, PlayerState self) {
        int toCall = Math.max(0, state.getCurrentBet() - self.getRoundContribution());
        if (toCall <= 0) {
            return 0.0d;
        }
        int effectiveCall = Math.min(toCall, self.getChips());
        int pot = state.getPot() != null ? state.getPot().getTotalPot() : 0;
        int denom = pot + effectiveCall;
        return denom > 0 ? (double) effectiveCall / (double) denom : 0.0d;
    }

    public static String describeAction(Action action) {
        if (action == null) {
            return "NONE";
        }
        if (action.getAmount() > 0) {
            return action.getType().name() + " " + action.getAmount();
        }
        return action.getType().name();
    }
}
