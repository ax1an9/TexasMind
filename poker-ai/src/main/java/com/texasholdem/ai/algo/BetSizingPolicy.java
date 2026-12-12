package com.texasholdem.ai.algo;

import com.texasholdem.core.model.GamePhase;

/**
 * Single source of truth for discrete pot-fraction bet/raise sizing across
 * {@link LegalActionGenerator}, {@link MonteCarloAgent}, {@link IsMctsAgent},
 * and {@link MccfrAbstraction}.
 */
public final class BetSizingPolicy {
    public static final double SMALL_BET = 0.33d;
    public static final double HALF_POT = 0.50d;
    public static final double MED_BET = 0.75d;
    public static final double FULL_POT = 1.00d;
    public static final double OVER_BET = 1.25d;

    public static final double BASE_BLUFF_FLOOR = 0.14d;
    public static final double MAX_BLUFF_PROB = 0.28d;

    private BetSizingPolicy() {
    }

    public static double[] potFractionsFor(GamePhase phase, BoardTextureAnalyzer.BoardTexture texture) {
        if (phase == GamePhase.RIVER) {
            return new double[]{SMALL_BET, MED_BET, OVER_BET};
        }
        if (phase == GamePhase.PRE_FLOP || texture == BoardTextureAnalyzer.BoardTexture.DRY) {
            return new double[]{SMALL_BET, MED_BET};
        }
        return new double[]{HALF_POT, FULL_POT};
    }
}
