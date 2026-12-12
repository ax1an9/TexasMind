package com.texasholdem.ai.algo;

import com.texasholdem.core.model.Card;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;

import java.util.List;

/**
 * Pure domain preflop hand strength (Chen-style normalized to [0, 1]) and
 * positional awareness derived strictly from table geometry (dealer button &amp; seat count).
 * Zero coupling to opponent statistics or persistence.
 */
public final class PreflopHandChart {
    private PreflopHandChart() {
    }

    /**
     * Evaluates two hole cards using a normalized Chen formula in [0.0, 1.0].
     */
    public static double evaluateHoleCards(List<Card> holeCards) {
        if (holeCards == null || holeCards.size() < 2) {
            return 0.30d;
        }
        Card c1 = holeCards.get(0);
        Card c2 = holeCards.get(1);
        int r1 = c1.getRank().getValue();
        int r2 = c2.getRank().getValue();
        int high = Math.max(r1, r2);
        int low = Math.min(r1, r2);
        boolean suited = c1.getSuit() == c2.getSuit();
        boolean pair = high == low;

        double chen = highCardScore(high);
        if (pair) {
            chen = Math.max(5.0d, chen * 2.0d);
            if (high == 5) {
                chen += 1.0d;
            }
        } else {
            if (suited) {
                chen += 2.0d;
            }
            int gap = high - low - 1;
            if (gap == 1) {
                chen -= 1.0d;
            } else if (gap == 2) {
                chen -= 2.0d;
            } else if (gap == 3) {
                chen -= 4.0d;
            } else if (gap >= 4) {
                chen -= 5.0d;
            }
            if (gap <= 1 && high < 12) {
                chen += 1.0d; // straight potential bonus for connectors / 1-gappers under Q
            }
        }

        // Map Chen range [-1, 20] -> [0.15, 0.96] approximate heads-up equity scale
        double clamped = Math.max(-1.0d, Math.min(20.0d, chen));
        double norm = (clamped + 1.0d) / 21.0d;
        return 0.18d + norm * 0.72d;
    }

    /**
     * Adjusts preflop strength for number of active opponents (multiway equity shrinks).
     */
    public static double multiwayAdjustedStrength(List<Card> holeCards, int activeOpponents) {
        double hu = evaluateHoleCards(holeCards);
        int opps = Math.max(1, activeOpponents);
        if (opps == 1) {
            return hu;
        }
        // Smooth power decay for multiway pots while keeping strong pairs/broadways high
        return Math.max(0.08d, Math.min(0.95d, Math.pow(hu, 1.0d + 0.28d * (opps - 1))));
    }

    /**
     * Returns canonical preflop tier label (T1 Premium .. T5 Trash).
     */
    public static String tierLabel(List<Card> holeCards) {
        double s = evaluateHoleCards(holeCards);
        if (s >= 0.78d) return "T1_PREMIUM";
        if (s >= 0.66d) return "T2_STRONG";
        if (s >= 0.54d) return "T3_PLAYABLE";
        if (s >= 0.42d) return "T4_SPECULATIVE";
        return "T5_WEAK";
    }

    /**
     * Returns positional group label: BTN, CO, MP, EP, SB, BB.
     */
    public static String positionLabel(GameState state, PlayerState self) {
        List<PlayerState> players = state.getPlayers();
        int n = players.size();
        if (n <= 1) {
            return "BTN";
        }
        int selfIdx = -1;
        for (int i = 0; i < n; i++) {
            if (players.get(i).getSeatId().equals(self.getSeatId())) {
                selfIdx = i;
                break;
            }
        }
        if (selfIdx < 0) {
            return "MP";
        }
        int dealer = state.getDealerPosition();
        int rel = (selfIdx - dealer + n) % n;
        if (n == 2) {
            return rel == 0 ? "BTN" : "BB";
        }
        if (rel == 0) return "BTN";
        if (rel == 1) return "SB";
        if (rel == 2) return "BB";
        if (rel == n - 1) return "CO";
        if (rel == 3 && n >= 6) return "EP";
        return "MP";
    }

    /**
     * Small positional equity/playability bonus (late position acts last postflop).
     */
    public static double positionBonus(String posLabel) {
        if ("BTN".equals(posLabel)) return 0.04d;
        if ("CO".equals(posLabel)) return 0.025d;
        if ("MP".equals(posLabel)) return 0.005d;
        if ("BB".equals(posLabel)) return 0.0d;
        if ("SB".equals(posLabel)) return -0.015d;
        return -0.025d; // EP
    }

    private static double highCardScore(int rankValue) {
        switch (rankValue) {
            case 14: return 10.0d;
            case 13: return 8.0d;
            case 12: return 7.0d;
            case 11: return 6.0d;
            default: return rankValue / 2.0d;
        }
    }
}
