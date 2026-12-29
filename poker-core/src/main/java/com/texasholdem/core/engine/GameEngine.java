package com.texasholdem.core.engine;

import com.texasholdem.core.eval.HandEvaluator;
import com.texasholdem.core.eval.HandValue;
import com.texasholdem.core.model.Action;
import com.texasholdem.core.model.AllInAction;
import com.texasholdem.core.model.BetAction;
import com.texasholdem.core.model.CallAction;
import com.texasholdem.core.model.Card;
import com.texasholdem.core.model.CheckAction;
import com.texasholdem.core.model.Deck;
import com.texasholdem.core.model.FoldAction;
import com.texasholdem.core.model.GameConfig;
import com.texasholdem.core.model.GamePhase;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;
import com.texasholdem.core.model.PotInfo;
import com.texasholdem.core.model.PotSlice;
import com.texasholdem.core.model.RaiseAction;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class GameEngine {
    private final HandEvaluator handEvaluator;

    public GameEngine() {
        this(new HandEvaluator());
    }

    public GameEngine(HandEvaluator handEvaluator) {
        this.handEvaluator = handEvaluator;
    }

    public GameState startNewHand(GameConfig config, List<PlayerState> seats, int dealerPosition, long seed,
            int handNumber) {
        if (seats == null || seats.size() < 2) {
            throw new IllegalArgumentException("At least two players are required");
        }
        if (seats.size() > config.getMaxPlayers()) {
            throw new IllegalArgumentException("Too many players for this table");
        }

        Deck deck = Deck.standardShuffled(seed);
        List<Card> shuffled = deck.getCards();
        int deckIndex = 0;

        List<PlayerState> players = new ArrayList<PlayerState>();
        for (PlayerState seat : seats) {
            if (seat.getChips() <= 0) {
                throw new IllegalArgumentException("All seated players must have positive chips");
            }
            List<Card> holeCards = new ArrayList<Card>();
            holeCards.add(shuffled.get(deckIndex++));
            holeCards.add(shuffled.get(deckIndex++));
            players.add(seat.resetForNewHand(holeCards));
        }

        int normalizedDealer = normalizePosition(dealerPosition, players.size());

        int smallBlindIndex;
        int bigBlindIndex;
        int firstToAct;

        if (players.size() == 2) {
            // Heads-up: dealer is SB, other player is BB. Dealer acts first preflop.
            smallBlindIndex = normalizedDealer;
            bigBlindIndex = (normalizedDealer + 1) % players.size();
            firstToAct = smallBlindIndex;
        } else {
            // 3+ players: SB is next after dealer, BB after SB. First to act is after BB.
            smallBlindIndex = (normalizedDealer + 1) % players.size();
            bigBlindIndex = (smallBlindIndex + 1) % players.size();
            firstToAct = (bigBlindIndex + 1) % players.size();
        }

        if (config.getAnte() > 0) {
            for (int i = 0; i < players.size(); i++) {
                players.set(i, players.get(i).postAnte(config.getAnte()));
            }
        }

        players.set(smallBlindIndex, postBlind(players.get(smallBlindIndex), config.getSmallBlind()));
        players.set(bigBlindIndex, postBlind(players.get(bigBlindIndex), config.getBigBlind()));

        // Blinds are forced bets, not voluntary actions — reset acted flags
        // so SB/BB get a proper turn to act preflop
        players.set(smallBlindIndex, players.get(smallBlindIndex).withActedThisRound(false));
        players.set(bigBlindIndex, players.get(bigBlindIndex).withActedThisRound(false));

        int currentBet = Math.max(
                players.get(smallBlindIndex).getRoundContribution(),
                players.get(bigBlindIndex).getRoundContribution());
        int bigBlind = config.getBigBlind();
        PotInfo pot = PotInfo.fromPlayers(players);

        // Ensure firstToAct points to a player who can act (handles blind all-in edge cases)
        if (!players.get(firstToAct).canAct()) {
            firstToAct = nextActiveIndex(players, firstToAct);
        }

        GameState initial = new GameState(GamePhase.PRE_FLOP, Collections.<Card>emptyList(), players, pot,
                Collections.<Action>emptyList(), normalizedDealer, firstToAct, currentBet, handNumber, 1,
                shuffled, deckIndex, bigBlind, bigBlind, currentBet);

        if (firstToAct < 0 || (countPlayersWhoCanAct(players) <= 1 && allActiveMatched(players, currentBet))) {
            return advanceStreet(initial, players, Collections.<Action>emptyList());
        }
        return initial;
    }

    public GameState applyAction(GameState state, Action action) {
        if (state.getPhase() == GamePhase.SETTLED) {
            throw new IllegalStateException("Hand is already settled");
        }
        int currentIndex = state.getCurrentPlayerPosition();
        if (currentIndex < 0) {
            throw new IllegalStateException("No active player to act");
        }

        PlayerState actor = state.getPlayers().get(currentIndex);
        if (!actor.getSeatId().equals(action.getPlayerId())) {
            throw new IllegalArgumentException("Action does not match current player");
        }
        if (actor.isFolded() || actor.isAllIn()) {
            throw new IllegalStateException("Actor cannot take an action");
        }

        List<PlayerState> players = new ArrayList<PlayerState>(state.getPlayers());
        List<Action> history = new ArrayList<Action>(state.getActionHistory());
        action.setPhase(state.getPhase());
        history.add(action);

        int currentBet = state.getCurrentBet();
        int minRaiseIncrement = state.getMinRaiseIncrement();
        int lastFullRaiseBet = state.getLastFullRaiseBet();
        int bigBlind = state.getBigBlind();
        boolean fullRaise = false;
        boolean incompleteAllInRaise = false;
        PlayerState updatedActor;

        switch (action) {
            case FoldAction ignored -> updatedActor = actor.fold();
            case CheckAction ignored -> {
                if (actor.getRoundContribution() != currentBet) {
                    throw new IllegalArgumentException("Cannot check when facing a bet");
                }
                updatedActor = actor.withActedThisRound(true);
            }
            case CallAction ignored -> updatedActor = commitToTarget(actor, currentBet);
            case BetAction bet -> {
                if (currentBet > 0) {
                    throw new IllegalArgumentException("Cannot bet when facing an existing bet; use RAISE");
                }
                int maxTarget = actor.getRoundContribution() + actor.getChips();
                int minBet = Math.max(1, bigBlind);
                if (bet.getAmount() <= 0) {
                    throw new IllegalArgumentException("Bet must be positive");
                }
                if (bet.getAmount() < minBet && bet.getAmount() < maxTarget) {
                    throw new IllegalArgumentException("Bet must be at least big blind (" + minBet + ") unless all-in");
                }
                updatedActor = commitToTarget(actor, bet.getAmount());
                int newContribution = updatedActor.getRoundContribution();
                if (newContribution > currentBet) {
                    int cumulativeDelta = newContribution - lastFullRaiseBet;
                    if (cumulativeDelta >= minRaiseIncrement) {
                        fullRaise = true;
                        minRaiseIncrement = Math.max(minRaiseIncrement, cumulativeDelta);
                        lastFullRaiseBet = newContribution;
                    } else {
                        incompleteAllInRaise = true;
                    }
                    currentBet = newContribution;
                }
            }
            case RaiseAction raise -> {
                if (!actor.canReopenRaise()) {
                    throw new IllegalArgumentException("Action is capped due to incomplete all-in raise");
                }
                if (raise.getAmount() <= currentBet) {
                    throw new IllegalArgumentException("Bet or raise must exceed the current bet");
                }
                int maxTarget = actor.getRoundContribution() + actor.getChips();
                int minRaiseTarget = currentBet + Math.max(1, minRaiseIncrement);
                if (raise.getAmount() < minRaiseTarget && raise.getAmount() < maxTarget) {
                    throw new IllegalArgumentException(
                            "Raise must be at least " + minRaiseTarget + " unless all-in");
                }
                updatedActor = commitToTarget(actor, raise.getAmount());
                int newContribution = updatedActor.getRoundContribution();
                if (newContribution > currentBet) {
                    int cumulativeDelta = newContribution - lastFullRaiseBet;
                    if (cumulativeDelta >= minRaiseIncrement) {
                        fullRaise = true;
                        minRaiseIncrement = Math.max(minRaiseIncrement, cumulativeDelta);
                        lastFullRaiseBet = newContribution;
                    } else {
                        incompleteAllInRaise = true;
                    }
                    currentBet = newContribution;
                }
            }
            case AllInAction ignored -> {
                int allInTarget = actor.getRoundContribution() + actor.getChips();
                if (!actor.canReopenRaise() && allInTarget > currentBet) {
                    throw new IllegalArgumentException("Action is capped due to incomplete all-in raise");
                }
                updatedActor = commitToTarget(actor, allInTarget);
                int newContribution = updatedActor.getRoundContribution();
                if (newContribution > currentBet) {
                    int cumulativeDelta = newContribution - lastFullRaiseBet;
                    if (cumulativeDelta >= minRaiseIncrement) {
                        fullRaise = true;
                        minRaiseIncrement = Math.max(minRaiseIncrement, cumulativeDelta);
                        lastFullRaiseBet = newContribution;
                    } else {
                        incompleteAllInRaise = true;
                    }
                    currentBet = newContribution;
                }
            }
        }

        players.set(currentIndex, updatedActor);
        if (fullRaise) {
            players = resetForFullRaise(players, currentIndex);
        } else if (incompleteAllInRaise) {
            players = updateForIncompleteAllInRaise(players, currentIndex);
        }

        if (countPlayersStillIn(players) <= 1) {
            return settleByFold(state, players, history);
        }

        if (isBettingRoundComplete(players, currentBet)) {
            return advanceStreet(state, players, history);
        }

        int nextPlayer = nextActiveIndex(players, currentIndex);
        if (nextPlayer < 0) {
            return advanceStreet(state, players, history);
        }

        PotInfo pot = PotInfo.fromPlayers(players);
        return new GameState(state.getPhase(), state.getBoard(), players, pot, history, state.getDealerPosition(),
                nextPlayer, currentBet, state.getHandNumber(), state.getRoundNumber(), state.getDeck(),
                state.getDeckIndex(), bigBlind, minRaiseIncrement, lastFullRaiseBet);
    }

    private GameState settleByFold(GameState state, List<PlayerState> players, List<Action> history) {
        int winnerIndex = -1;
        for (int i = 0; i < players.size(); i++) {
            if (!players.get(i).isFolded()) {
                winnerIndex = i;
                break;
            }
        }

        int potAmount = PotInfo.fromPlayers(players).getTotalPot();
        List<PlayerState> settledPlayers = new ArrayList<PlayerState>(players);
        PlayerState winner = settledPlayers.get(winnerIndex);
        settledPlayers.set(winnerIndex, winner.withChips(winner.getChips() + potAmount));

        return new GameState(GamePhase.SETTLED, state.getBoard(), settledPlayers, PotInfo.empty(), history,
                state.getDealerPosition(), -1, 0, state.getHandNumber(), state.getRoundNumber(), state.getDeck(),
                state.getDeckIndex(), state.getBigBlind(), Math.max(1, state.getBigBlind()));
    }

    private GameState advanceStreet(GameState state, List<PlayerState> players, List<Action> history) {
        GamePhase nextPhase = nextPhase(state.getPhase());
        if (nextPhase == GamePhase.SHOWDOWN) {
            return settleShowdown(state, players, history);
        }

        List<Card> board = new ArrayList<Card>(state.getBoard());
        int deckIndex = state.getDeckIndex();
        if (nextPhase == GamePhase.FLOP) {
            board.add(state.getDeck().get(deckIndex++));
            board.add(state.getDeck().get(deckIndex++));
            board.add(state.getDeck().get(deckIndex++));
        } else if (nextPhase == GamePhase.TURN || nextPhase == GamePhase.RIVER) {
            board.add(state.getDeck().get(deckIndex++));
        }

        List<PlayerState> resetPlayers = resetForNewRound(players);
        int currentPlayer = nextActiveIndex(resetPlayers, state.getDealerPosition());
        PotInfo pot = PotInfo.fromPlayers(resetPlayers);
        int nextMinRaise = Math.max(1, state.getBigBlind());

        // If <= 1 player can still act (everyone else is folded or all-in), auto run-out to showdown
        if (currentPlayer < 0 || countPlayersWhoCanAct(resetPlayers) <= 1) {
            GameState intermediate = new GameState(nextPhase, board, resetPlayers, pot, history,
                    state.getDealerPosition(), -1, 0, state.getHandNumber(), state.getRoundNumber() + 1,
                    state.getDeck(), deckIndex, state.getBigBlind(), nextMinRaise);
            return advanceStreet(intermediate, resetPlayers, history);
        }

        return new GameState(nextPhase, board, resetPlayers, pot, history, state.getDealerPosition(), currentPlayer, 0,
                state.getHandNumber(), state.getRoundNumber() + 1, state.getDeck(), deckIndex,
                state.getBigBlind(), nextMinRaise);
    }

    private GameState settleShowdown(GameState state, List<PlayerState> players, List<Action> history) {
        PotInfo pot = PotInfo.fromPlayers(players);
        Map<String, Integer> winnings = new LinkedHashMap<String, Integer>();
        for (PlayerState player : players) {
            winnings.put(player.getSeatId(), 0);
        }

        for (PotSlice slice : buildSlices(pot)) {
            List<PlayerState> eligible = new ArrayList<PlayerState>();
            for (PlayerState player : players) {
                if (!player.isFolded() && slice.getEligibleSeatIds().contains(player.getSeatId())) {
                    eligible.add(player);
                }
            }
            if (eligible.isEmpty()) {
                continue;
            }

            Map<PlayerState, HandValue> values = new HashMap<PlayerState, HandValue>();
            HandValue best = null;
            for (PlayerState player : eligible) {
                List<Card> allCards = new ArrayList<Card>(state.getBoard());
                allCards.addAll(player.getHoleCards());
                HandValue value = handEvaluator.evaluateBest(allCards);
                values.put(player, value);
                if (best == null || value.compareTo(best) > 0) {
                    best = value;
                }
            }

            List<PlayerState> winners = new ArrayList<PlayerState>();
            for (PlayerState player : eligible) {
                if (values.get(player).compareTo(best) == 0) {
                    winners.add(player);
                }
            }

            final int dealerPos = state.getDealerPosition();
            final int seatCount = players.size();
            Map<String, Integer> seatIndices = new HashMap<String, Integer>();
            for (int i = 0; i < seatCount; i++) {
                seatIndices.put(players.get(i).getSeatId(), i);
            }
            winners.sort((w1, w2) -> {
                int idx1 = seatIndices.get(w1.getSeatId());
                int idx2 = seatIndices.get(w2.getSeatId());
                int dist1 = Math.floorMod(idx1 - dealerPos - 1, seatCount);
                int dist2 = Math.floorMod(idx2 - dealerPos - 1, seatCount);
                return Integer.compare(dist1, dist2);
            });

            int amount = slice.getAmount();
            int share = amount / winners.size();
            int remainder = amount % winners.size();
            for (int i = 0; i < winners.size(); i++) {
                PlayerState winner = winners.get(i);
                int award = share + (i < remainder ? 1 : 0);
                winnings.put(winner.getSeatId(), winnings.get(winner.getSeatId()) + award);
            }
        }

        List<PlayerState> settledPlayers = new ArrayList<PlayerState>();
        for (PlayerState player : players) {
            settledPlayers.add(player.withChips(player.getChips() + winnings.get(player.getSeatId())));
        }

        return new GameState(GamePhase.SETTLED, state.getBoard(), settledPlayers, PotInfo.empty(), history,
                state.getDealerPosition(), -1, 0, state.getHandNumber(), state.getRoundNumber(), state.getDeck(),
                state.getDeckIndex(), state.getBigBlind(), Math.max(1, state.getBigBlind()));
    }

    private List<PotSlice> buildSlices(PotInfo pot) {
        List<PotSlice> slices = new ArrayList<PotSlice>();
        if (pot.getMainPot() > 0) {
            slices.add(pot.getMainPotSlice());
        }
        slices.addAll(pot.getSidePots());
        return slices;
    }

    private PlayerState postBlind(PlayerState player, int blindAmount) {
        return player.commit(blindAmount, blindAmount);
    }

    private PlayerState commitToTarget(PlayerState player, int targetRoundContribution) {
        int toPay = Math.max(0, targetRoundContribution - player.getRoundContribution());
        return player.commit(toPay, targetRoundContribution);
    }

    private List<PlayerState> resetForNewRound(List<PlayerState> players) {
        List<PlayerState> reset = new ArrayList<PlayerState>();
        for (PlayerState player : players) {
            reset.add(player.rebuild(player.getChips(), player.getHoleCards(), player.isFolded(), player.isAllIn(), 0,
                    player.getTotalContribution(), false));
        }
        return reset;
    }

    private List<PlayerState> resetForFullRaise(List<PlayerState> players, int actorIndex) {
        List<PlayerState> reset = new ArrayList<PlayerState>();
        for (int i = 0; i < players.size(); i++) {
            PlayerState player = players.get(i);
            if (i == actorIndex) {
                reset.add(player.withActedThisRound(true));
            } else if (!player.isFolded() && !player.isAllIn()) {
                reset.add(player.withActedThisRound(false).withCanReopenRaise(true));
            } else {
                reset.add(player);
            }
        }
        return reset;
    }

    private List<PlayerState> updateForIncompleteAllInRaise(List<PlayerState> players, int actorIndex) {
        List<PlayerState> updated = new ArrayList<PlayerState>();
        for (int i = 0; i < players.size(); i++) {
            PlayerState player = players.get(i);
            if (i == actorIndex) {
                updated.add(player);
            } else if (!player.isFolded() && !player.isAllIn()) {
                if (player.isActedThisRound()) {
                    updated.add(player.withActedThisRound(false).withCanReopenRaise(false));
                } else {
                    updated.add(player);
                }
            } else {
                updated.add(player);
            }
        }
        return updated;
    }

    private boolean isBettingRoundComplete(List<PlayerState> players, int currentBet) {
        for (PlayerState player : players) {
            if (player.isFolded() || player.isAllIn()) {
                continue;
            }
            if (!player.isActedThisRound() || player.getRoundContribution() != currentBet) {
                return false;
            }
        }
        return true;
    }

    private boolean allActiveMatched(List<PlayerState> players, int currentBet) {
        for (PlayerState player : players) {
            if (player.isFolded() || player.isAllIn()) {
                continue;
            }
            if (player.getRoundContribution() != currentBet) {
                return false;
            }
        }
        return true;
    }

    private int countPlayersStillIn(List<PlayerState> players) {
        int count = 0;
        for (PlayerState player : players) {
            if (!player.isFolded()) {
                count++;
            }
        }
        return count;
    }

    private int countPlayersWhoCanAct(List<PlayerState> players) {
        int count = 0;
        for (PlayerState player : players) {
            if (player.canAct()) {
                count++;
            }
        }
        return count;
    }

    private int nextActiveIndex(List<PlayerState> players, int startIndex) {
        int size = players.size();
        for (int offset = 1; offset <= size; offset++) {
            int index = (startIndex + offset) % size;
            PlayerState player = players.get(index);
            if (player.canAct()) {
                return index;
            }
        }
        return -1;
    }

    private int normalizePosition(int position, int size) {
        int normalized = position % size;
        return normalized < 0 ? normalized + size : normalized;
    }

    private GamePhase nextPhase(GamePhase phase) {
        switch (phase) {
            case PRE_FLOP:
                return GamePhase.FLOP;
            case FLOP:
                return GamePhase.TURN;
            case TURN:
                return GamePhase.RIVER;
            case RIVER:
                return GamePhase.SHOWDOWN;
            default:
                return GamePhase.SETTLED;
        }
    }
}
