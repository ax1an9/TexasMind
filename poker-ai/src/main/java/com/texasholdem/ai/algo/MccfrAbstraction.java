package com.texasholdem.ai.algo;

import com.texasholdem.ai.HandStrengthEstimator;
import com.texasholdem.core.model.Action;
import com.texasholdem.core.model.ActionType;
import com.texasholdem.core.model.AllInAction;
import com.texasholdem.core.model.BetAction;
import com.texasholdem.core.model.CallAction;
import com.texasholdem.core.model.CheckAction;
import com.texasholdem.core.model.FoldAction;
import com.texasholdem.core.model.GamePhase;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;
import com.texasholdem.core.model.RaiseAction;

import java.util.List;

/**
 * Shared state and action abstraction for {@link MccfrTrainer} and {@link MccfrAgent}.
 * Purely derived from public betting history, table geometry, and private hand strength
 * (zero opponent identity or HUD statistics).
 */
public final class MccfrAbstraction {
    public static final int NUM_SLOTS = 6;
    public static final int SLOT_FOLD = 0;
    public static final int SLOT_CHECK_CALL = 1;
    public static final int SLOT_BET_SMALL = 2;
    public static final int SLOT_BET_MED = 3;
    public static final int SLOT_BET_OVER = 4;
    public static final int SLOT_ALL_IN = 5;

    public static final int NUM_BUCKETS = 8;

    private static final HandStrengthEstimator STRENGTH_ESTIMATOR = new HandStrengthEstimator();

    private MccfrAbstraction() {
    }

    /**
     * Maps the current legal actions into the 5 canonical abstract slots.
     * Illegal or redundant slots are {@code null}.
     */
    public static Action[] mapLegalSlots(GameState state, PlayerState self, boolean allowRaise) {
        Action[] slots = new Action[NUM_SLOTS];
        String seatId = self.getSeatId();
        int currentBet = state.getCurrentBet();
        int toCall = Math.max(0, currentBet - self.getRoundContribution());
        int chips = self.getChips();
        int maxTarget = self.getRoundContribution() + chips;
        int pot = Math.max(1, state.getPot() != null ? state.getPot().getTotalPot() : 0);
        int bigBlind = Math.max(1, state.getBigBlind() > 0 ? state.getBigBlind() : 2);
        int minInc = Math.max(bigBlind, state.getMinRaiseIncrement());

        if (toCall > 0) {
            slots[SLOT_FOLD] = new FoldAction(seatId);
            if (chips <= toCall) {
                slots[SLOT_ALL_IN] = new AllInAction(seatId);
                return slots;
            }
            slots[SLOT_CHECK_CALL] = new CallAction(seatId);
        } else {
            slots[SLOT_CHECK_CALL] = new CheckAction(seatId);
            if (chips <= 0) {
                return slots;
            }
        }

        if (allowRaise && chips > 0) {
            Action small = buildSized(seatId, currentBet, toCall, pot, bigBlind, minInc, maxTarget, BetSizingPolicy.SMALL_BET);
            Action med = buildSized(seatId, currentBet, toCall, pot, bigBlind, minInc, maxTarget, BetSizingPolicy.MED_BET);
            Action over = buildSized(seatId, currentBet, toCall, pot, bigBlind, minInc, maxTarget, BetSizingPolicy.OVER_BET);
            if (small != null) {
                slots[SLOT_BET_SMALL] = small;
            }
            if (med != null && (small == null || med.getAmount() != small.getAmount())) {
                slots[SLOT_BET_MED] = med;
            }
            if (over != null
                    && (med == null || over.getAmount() != med.getAmount())
                    && (small == null || over.getAmount() != small.getAmount())) {
                slots[SLOT_BET_OVER] = over;
            }
            slots[SLOT_ALL_IN] = new AllInAction(seatId);
        }

        return slots;
    }

    private static Action buildSized(String seatId, int currentBet, int toCall, int pot,
                                     int bigBlind, int minInc, int maxTarget, double fraction) {
        if (currentBet == 0) {
            int bet = Math.max(bigBlind, (int) Math.round(pot * fraction));
            if (bet >= maxTarget) {
                return null;
            }
            return new BetAction(seatId, bet);
        }
        int minRaiseTarget = currentBet + minInc;
        if (minRaiseTarget >= maxTarget) {
            return null;
        }
        int desired = currentBet + Math.max(minInc, (int) Math.round((pot + toCall) * fraction));
        int target = Math.max(minRaiseTarget, Math.min(desired, maxTarget));
        if (target >= maxTarget) {
            return null;
        }
        return new RaiseAction(seatId, target);
    }

    /**
     * Fast hand strength estimate in [0, 1] used for consistent bucketing between
     * offline MCCFR training and online blueprint lookup.
     */
    public static double fastStrength(GameState state, PlayerState self) {
        if (state.getPhase() == GamePhase.PRE_FLOP || state.getBoard().isEmpty()) {
            return PreflopHandChart.evaluateHoleCards(self.getHoleCards());
        }
        double made = STRENGTH_ESTIMATOR.estimate(state, self).getStrength();
        BoardTextureAnalyzer.Analysis boardInfo = BoardTextureAnalyzer.analyze(
                self.getHoleCards(), state.getBoard(), state.getPhase());
        return Math.max(0.0d, Math.min(1.0d, made + boardInfo.getDrawEquityBonus()));
    }

    public static int handBucket(double strength) {
        int b = (int) Math.floor(Math.max(0.0d, Math.min(0.9999d, strength)) * NUM_BUCKETS);
        return Math.max(0, Math.min(NUM_BUCKETS - 1, b));
    }

    public static String infoSetKey(GameState state, PlayerState self, int bucket) {
        String phase = phaseCode(state.getPhase());
        String pos = positionGroup(PreflopHandChart.positionLabel(state, self));
        String betSeq = currentStreetBetCode(state);
        return phase + "|" + pos + "|b" + bucket + "|" + betSeq;
    }

    public static String coarseInfoSetKey(GameState state, PlayerState self, int bucket) {
        String phase = phaseCode(state.getPhase());
        String pos = positionGroup(PreflopHandChart.positionLabel(state, self));
        return phase + "|" + pos + "|b" + bucket;
    }

    private static String phaseCode(GamePhase phase) {
        if (phase == null) return "U";
        switch (phase) {
            case PRE_FLOP: return "P";
            case FLOP: return "F";
            case TURN: return "T";
            case RIVER: return "R";
            default: return "O";
        }
    }

    private static String positionGroup(String posLabel) {
        if ("BTN".equals(posLabel) || "CO".equals(posLabel)) return "IP";
        return "OOP";
    }

    private static String currentStreetBetCode(GameState state) {
        GamePhase currentPhase = state.getPhase();
        List<Action> history = state.getActionHistory();
        StringBuilder sb = new StringBuilder(6);
        for (Action a : history) {
            if (a.getPhase() != currentPhase) {
                continue;
            }
            if (sb.length() >= 5) {
                break;
            }
            ActionType t = a.getType();
            if (t == ActionType.CHECK) sb.append('k');
            else if (t == ActionType.CALL) sb.append('c');
            else if (t == ActionType.BET || t == ActionType.RAISE) sb.append('r');
            else if (t == ActionType.ALL_IN) sb.append('a');
            else if (t == ActionType.FOLD) sb.append('f');
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }
}
