package com.texasholdem.ai.algo;

import com.texasholdem.core.eval.HandEvaluator;
import com.texasholdem.core.eval.HandValue;
import com.texasholdem.core.model.Card;
import com.texasholdem.core.model.Rank;
import com.texasholdem.core.model.Suit;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Pure Monte Carlo equity estimator using {@link HandEvaluator} from {@code poker-core}.
 * Samples random opponent hole cards and remaining community cards from the unseen deck.
 */
public final class MonteCarloEquity {
    private final HandEvaluator evaluator;

    public MonteCarloEquity() {
        this(new HandEvaluator());
    }

    public MonteCarloEquity(HandEvaluator evaluator) {
        this.evaluator = evaluator;
    }

    /**
     * Estimates hero win/tie equity against {@code opponentCount} random hands.
     */
    public double estimate(List<Card> heroHole, List<Card> board, int opponentCount,
                           int simulations, Random rng) {
        if (heroHole == null || heroHole.size() < 2) {
            return 0.0d;
        }
        int opps = Math.max(1, opponentCount);
        int sims = Math.max(1, simulations);
        int boardMissing = Math.max(0, 5 - (board != null ? board.size() : 0));
        int cardsNeeded = boardMissing + opps * 2;

        Set<Card> known = new HashSet<Card>(heroHole);
        if (board != null) {
            known.addAll(board);
        }
        List<Card> deckList = new ArrayList<Card>(52 - known.size());
        for (Suit s : Suit.values()) {
            for (Rank r : Rank.values()) {
                Card c = new Card(r, s);
                if (!known.contains(c)) {
                    deckList.add(c);
                }
            }
        }
        Card[] pool = deckList.toArray(new Card[deckList.size()]);
        if (pool.length < cardsNeeded) {
            return 0.5d;
        }

        double equitySum = 0.0d;
        List<Card> fullBoard = new ArrayList<Card>(5);
        List<Card> heroSeven = new ArrayList<Card>(7);
        List<Card> oppSeven = new ArrayList<Card>(7);

        for (int sim = 0; sim < sims; sim++) {
            // Partial Fisher-Yates shuffle for only cardsNeeded elements
            for (int i = 0; i < cardsNeeded; i++) {
                int j = i + rng.nextInt(pool.length - i);
                Card tmp = pool[i];
                pool[i] = pool[j];
                pool[j] = tmp;
            }

            fullBoard.clear();
            if (board != null) {
                fullBoard.addAll(board);
            }
            int idx = 0;
            for (int b = 0; b < boardMissing; b++) {
                fullBoard.add(pool[idx++]);
            }

            heroSeven.clear();
            heroSeven.addAll(fullBoard);
            heroSeven.add(heroHole.get(0));
            heroSeven.add(heroHole.get(1));
            HandValue heroVal = evaluator.evaluateBest(heroSeven);

            boolean beaten = false;
            int ties = 0;
            for (int o = 0; o < opps; o++) {
                oppSeven.clear();
                oppSeven.addAll(fullBoard);
                oppSeven.add(pool[idx++]);
                oppSeven.add(pool[idx++]);
                HandValue oppVal = evaluator.evaluateBest(oppSeven);
                int cmp = heroVal.compareTo(oppVal);
                if (cmp < 0) {
                    beaten = true;
                    break;
                } else if (cmp == 0) {
                    ties++;
                }
            }

            if (!beaten) {
                equitySum += 1.0d / (ties + 1.0d);
            }
        }

        return equitySum / (double) sims;
    }
}
