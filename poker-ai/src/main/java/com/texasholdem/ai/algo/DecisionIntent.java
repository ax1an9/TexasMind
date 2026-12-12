package com.texasholdem.ai.algo;

import com.texasholdem.core.model.Action;
import com.texasholdem.core.model.ActionType;

/**
 * Single source of truth for classifying the strategic intent of a poker action
 * across all pure-domain agents ({@link MonteCarloAgent}, {@link MccfrAgent}, etc.).
 */
public enum DecisionIntent {
    VALUE,
    SEMI_BLUFF,
    BLUFF,
    POT_CONTROL,
    DEFEND,
    FOLD;

    private static final double VALUE_BET_THRESHOLD = 0.54d;
    private static final double POT_CONTROL_THRESHOLD = 0.55d;

    public static DecisionIntent classify(Action chosen, double strengthOrEquity,
                                          BoardTextureAnalyzer.Analysis boardInfo) {
        if (chosen == null || chosen.getType() == ActionType.FOLD) {
            return FOLD;
        }
        ActionType t = chosen.getType();
        if (t == ActionType.CHECK || t == ActionType.CALL) {
            return strengthOrEquity >= POT_CONTROL_THRESHOLD ? POT_CONTROL : DEFEND;
        }
        if (strengthOrEquity >= VALUE_BET_THRESHOLD) {
            return VALUE;
        }
        if (boardInfo != null && boardInfo.hasDraw()) {
            return SEMI_BLUFF;
        }
        return BLUFF;
    }
}
