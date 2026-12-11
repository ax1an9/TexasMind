package com.texasholdem.ai;

import com.texasholdem.core.eval.HandEvaluator;
import com.texasholdem.core.eval.HandValue;
import com.texasholdem.core.model.Card;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.HandRank;
import com.texasholdem.core.model.PlayerState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Shared heuristic hand strength estimator used by both {@link SimpleHoldemAgent}
 * and {@link HintAdvisor} to avoid duplicated evaluation logic.
 */
public final class HandStrengthEstimator {
    private final HandEvaluator handEvaluator;

    public HandStrengthEstimator() {
        this(new HandEvaluator());
    }

    public HandStrengthEstimator(HandEvaluator handEvaluator) {
        this.handEvaluator = handEvaluator;
    }

    public Estimate estimate(GameState state, PlayerState self) {
        List<Card> knownCards = new ArrayList<Card>(state.getBoard());
        knownCards.addAll(self.getHoleCards());

        if (knownCards.size() >= 5) {
            HandValue value = handEvaluator.evaluateBest(knownCards);
            double score = score(value.getHandRank());
            String rankName = handRankName(value.getHandRank());
            List<HintResult.StrengthFactor> factors = Collections.singletonList(
                    new HintResult.StrengthFactor("hand_rank", score, rankName));
            return new Estimate(score, factors, rankName);
        }

        if (self.getHoleCards().size() < 2) {
            return new Estimate(0.0d, Collections.<HintResult.StrengthFactor>emptyList(), "PRE_FLOP");
        }

        int first = self.getHoleCards().get(0).getRank().getValue();
        int second = self.getHoleCards().get(1).getRank().getValue();
        boolean pair = first == second;
        boolean suited = self.getHoleCards().get(0).getSuit() == self.getHoleCards().get(1).getSuit();
        int high = Math.max(first, second);
        int low = Math.min(first, second);
        int gap = high - low;

        List<HintResult.StrengthFactor> factors = new ArrayList<HintResult.StrengthFactor>();
        double base = 0.12d + (high - 2) / 12.0d * 0.2d;
        factors.add(new HintResult.StrengthFactor("base", base, "High card " + cardName(high)));

        double score = base;
        if (pair) {
            score += 0.45d;
            factors.add(new HintResult.StrengthFactor("pair", 0.45d, "Pocket pair " + cardName(first)));
        }
        if (suited) {
            score += 0.05d;
            factors.add(new HintResult.StrengthFactor("suited", 0.05d, "Suited hole cards"));
        }
        if (gap == 1) {
            score += 0.08d;
            factors.add(new HintResult.StrengthFactor("connector", 0.08d, cardName(high) + cardName(low) + " connected"));
        } else if (gap == 2) {
            score += 0.04d;
            factors.add(new HintResult.StrengthFactor("one_gapper", 0.04d, cardName(high) + cardName(low) + " one-gapper"));
        }
        if (high >= 11) {
            score += 0.08d;
            factors.add(new HintResult.StrengthFactor("broadway", 0.08d, "High card " + cardName(high) + " (J+)"));
        }
        score = Math.max(0.0d, Math.min(1.0d, score));

        return new Estimate(score, factors, "PRE_FLOP");
    }

    public double score(HandRank handRank) {
        switch (handRank) {
            case HIGH_CARD: return 0.12d;
            case ONE_PAIR: return 0.30d;
            case TWO_PAIR: return 0.44d;
            case THREE_OF_A_KIND: return 0.60d;
            case STRAIGHT: return 0.74d;
            case FLUSH: return 0.82d;
            case FULL_HOUSE: return 0.91d;
            case FOUR_OF_A_KIND: return 0.97d;
            case STRAIGHT_FLUSH:
            case ROYAL_FLUSH: return 1.0d;
            default: return 0.0d;
        }
    }

    private String handRankName(HandRank handRank) {
        switch (handRank) {
            case HIGH_CARD: return "High Card";
            case ONE_PAIR: return "One Pair";
            case TWO_PAIR: return "Two Pair";
            case THREE_OF_A_KIND: return "Three of a Kind";
            case STRAIGHT: return "Straight";
            case FLUSH: return "Flush";
            case FULL_HOUSE: return "Full House";
            case FOUR_OF_A_KIND: return "Four of a Kind";
            case STRAIGHT_FLUSH: return "Straight Flush";
            case ROYAL_FLUSH: return "Royal Flush";
            default: return "Unknown";
        }
    }

    private String cardName(int value) {
        switch (value) {
            case 14: return "A";
            case 13: return "K";
            case 12: return "Q";
            case 11: return "J";
            default: return String.valueOf(value);
        }
    }

    public static final class Estimate {
        private final double strength;
        private final List<HintResult.StrengthFactor> factors;
        private final String handRankName;

        public Estimate(double strength, List<HintResult.StrengthFactor> factors, String handRankName) {
            this.strength = strength;
            this.factors = Collections.unmodifiableList(new ArrayList<HintResult.StrengthFactor>(factors));
            this.handRankName = handRankName;
        }

        public double getStrength() { return strength; }
        public List<HintResult.StrengthFactor> getFactors() { return factors; }
        public String getHandRankName() { return handRankName; }
    }
}
