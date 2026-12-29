package com.texasholdem.ai.algo;

import com.texasholdem.core.model.Card;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;
import com.texasholdem.core.model.Rank;
import com.texasholdem.core.model.Suit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Enforces hidden-information fairness for AI agents.
 * <ul>
 *   <li>{@link #sanitize(GameState, String)} strips all opponent hole cards and the remaining deck
 *       so no agent can ever peek at hidden information.</li>
 *   <li>{@link #determinize(GameState, String, Random)} samples a plausible complete world from
 *       unseen cards (excluding viewer hole cards and visible board) for tree search / rollouts.</li>
 * </ul>
 */
public final class GameStateSanitizer {
    private GameStateSanitizer() {
    }

    public static GameState sanitize(GameState state, String viewerSeatId) {
        if (state == null) {
            return null;
        }
        List<PlayerState> sanitizedPlayers = new ArrayList<PlayerState>(state.getPlayers().size());
        for (PlayerState p : state.getPlayers()) {
            if (p.getSeatId().equals(viewerSeatId)) {
                sanitizedPlayers.add(p);
            } else {
                sanitizedPlayers.add(p.withHoleCards(Collections.<Card>emptyList()));
            }
        }
        return new GameState(
                state.getPhase(),
                state.getBoard(),
                sanitizedPlayers,
                state.getPot(),
                state.getActionHistory(),
                state.getDealerPosition(),
                state.getCurrentPlayerPosition(),
                state.getCurrentBet(),
                state.getHandNumber(),
                state.getRoundNumber(),
                Collections.<Card>emptyList(),
                0,
                state.getBigBlind(),
                state.getMinRaiseIncrement(),
                state.getLastFullRaiseBet());
    }

    public static GameState determinize(GameState state, String viewerSeatId, Random rng) {
        Set<Card> known = new HashSet<Card>(state.getBoard());
        for (PlayerState p : state.getPlayers()) {
            if (p.getSeatId().equals(viewerSeatId)) {
                known.addAll(p.getHoleCards());
            }
        }

        List<Card> unseen = new ArrayList<Card>(52);
        for (Suit suit : Suit.values()) {
            for (Rank rank : Rank.values()) {
                Card c = new Card(rank, suit);
                if (!known.contains(c)) {
                    unseen.add(c);
                }
            }
        }
        Collections.shuffle(unseen, rng);

        int idx = 0;
        List<PlayerState> determinizedPlayers = new ArrayList<PlayerState>(state.getPlayers().size());
        for (PlayerState p : state.getPlayers()) {
            if (p.getSeatId().equals(viewerSeatId)) {
                determinizedPlayers.add(p);
            } else if (!p.isFolded() && idx + 1 < unseen.size()) {
                List<Card> oppHole = new ArrayList<Card>(2);
                oppHole.add(unseen.get(idx++));
                oppHole.add(unseen.get(idx++));
                determinizedPlayers.add(p.withHoleCards(oppHole));
            } else {
                determinizedPlayers.add(p.withHoleCards(Collections.<Card>emptyList()));
            }
        }

        List<Card> remainingDeck = new ArrayList<Card>(unseen.subList(idx, unseen.size()));
        return new GameState(
                state.getPhase(),
                state.getBoard(),
                determinizedPlayers,
                state.getPot(),
                state.getActionHistory(),
                state.getDealerPosition(),
                state.getCurrentPlayerPosition(),
                state.getCurrentBet(),
                state.getHandNumber(),
                state.getRoundNumber(),
                remainingDeck,
                0,
                state.getBigBlind(),
                state.getMinRaiseIncrement(),
                state.getLastFullRaiseBet());
    }
}
