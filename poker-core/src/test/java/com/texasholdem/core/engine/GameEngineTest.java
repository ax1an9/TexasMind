package com.texasholdem.core.engine;

import com.texasholdem.core.model.Action;
import com.texasholdem.core.model.AllInAction;
import com.texasholdem.core.model.CallAction;
import com.texasholdem.core.model.Card;
import com.texasholdem.core.model.CheckAction;
import com.texasholdem.core.model.FoldAction;
import com.texasholdem.core.model.GameConfig;
import com.texasholdem.core.model.GamePhase;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;
import com.texasholdem.core.model.PotInfo;
import com.texasholdem.core.model.RaiseAction;
import com.texasholdem.core.model.Rank;
import com.texasholdem.core.model.Suit;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameEngineTest {
    @Test
    void settlesByFold() {
        GameEngine engine = new GameEngine();
        GameConfig config = new GameConfig(1, 2, 6, 200);
        List<PlayerState> seats = Arrays.asList(new PlayerState("p1", 200), new PlayerState("p2", 200));

        GameState state = engine.startNewHand(config, seats, 0, 7L, 1);
        Action action = new FoldAction(state.getCurrentPlayer().getSeatId());
        state = engine.applyAction(state, action);

        assertEquals(GamePhase.SETTLED, state.getPhase());
        assertEquals(400, totalChips(state));
    }

    @Test
    void reachesShowdownAndAwardsWinner() {
        GameEngine engine = new GameEngine();
        GameConfig config = new GameConfig(1, 2, 6, 200);
        List<PlayerState> seats = Arrays.asList(new PlayerState("p1", 200), new PlayerState("p2", 200));

        List<Card> deck = Arrays.asList(
                Card.of("Ah"), Card.of("Kc"),
                Card.of("As"), Card.of("Kd"),
                Card.of("Qh"), Card.of("Jh"), Card.of("Th"),
                Card.of("2c"), Card.of("3d"), Card.of("4s"), Card.of("5c"));

        GameState state = engine.startNewHand(config, seats, 0, 7L, 1);
        state = new GameState(state.getPhase(), state.getBoard(), state.getPlayers(), state.getPot(),
                state.getActionHistory(),
                state.getDealerPosition(), state.getCurrentPlayerPosition(), state.getCurrentBet(),
                state.getHandNumber(),
                state.getRoundNumber(), deck, 0, config.getBigBlind(), config.getBigBlind());

        while (state.getPhase() != GamePhase.SETTLED) {
            PlayerState current = state.getCurrentPlayer();
            if (current == null) {
                break;
            }
            if (state.getCurrentBet() == current.getRoundContribution()) {
                state = engine.applyAction(state, new CheckAction(current.getSeatId()));
            } else {
                state = engine.applyAction(state, new CallAction(current.getSeatId()));
            }
        }

        assertEquals(GamePhase.SETTLED, state.getPhase());
        assertEquals(400, totalChips(state));
    }

    @Test
    void conservesChipsWhenHighContributorFolds() {
        // Player A commits 100 then folds; B and C each commit 50 and stay in.
        PlayerState a = new PlayerState("A", 100).commit(100, 100).fold();
        PlayerState b = new PlayerState("B", 50).commit(50, 50);
        PlayerState c = new PlayerState("C", 50).commit(50, 50);

        PotInfo pot = PotInfo.fromPlayers(Arrays.asList(a, b, c));
        assertEquals(200, pot.getTotalPot());
        assertEquals(2, pot.getMainPotSlice().getEligibleSeatIds().size());
    }

    @Test
    void enforcesMinimumRaise() {
        GameEngine engine = new GameEngine();
        GameConfig config = new GameConfig(5, 10, 6, 200);
        List<PlayerState> seats = Arrays.asList(new PlayerState("p1", 200), new PlayerState("p2", 200));

        GameState state = engine.startNewHand(config, seats, 0, 42L, 1);
        String actor = state.getCurrentPlayer().getSeatId();

        // Current bet is 10, big blind is 10 -> minimum raise target is 20
        assertThrows(IllegalArgumentException.class,
                () -> engine.applyAction(state, new RaiseAction(actor, 15)));

        GameState raised = engine.applyAction(state, new RaiseAction(actor, 20));
        assertEquals(20, raised.getCurrentBet());
    }

    @Test
    void autoRunsOutWhenAllInConfrontationOccurs() {
        GameEngine engine = new GameEngine();
        GameConfig config = new GameConfig(5, 10, 6, 100);
        List<PlayerState> seats = Arrays.asList(new PlayerState("p1", 100), new PlayerState("p2", 100));

        GameState state = engine.startNewHand(config, seats, 0, 99L, 1);
        state = engine.applyAction(state, new AllInAction(state.getCurrentPlayer().getSeatId()));
        state = engine.applyAction(state, new CallAction(state.getCurrentPlayer().getSeatId()));

        assertEquals(GamePhase.SETTLED, state.getPhase());
        assertEquals(5, state.getBoard().size());
        assertEquals(200, totalChips(state));
    }

    @Test
    void handlesShortStackBlindAllIn() {
        GameEngine engine = new GameEngine();
        GameConfig config = new GameConfig(5, 10, 6, 100);
        List<PlayerState> seats = Arrays.asList(new PlayerState("p1", 5), new PlayerState("p2", 5));

        GameState state = engine.startNewHand(config, seats, 0, 11L, 1);
        assertEquals(GamePhase.SETTLED, state.getPhase());
        assertEquals(10, totalChips(state));
    }

    @Test
    void cardEqualsHandlesNullAndDifferentTypes() {
        Card aceSpades = new Card(Rank.ACE, Suit.SPADES);
        assertFalse(aceSpades.equals(null));
        assertFalse(aceSpades.equals("AS"));
        assertTrue(aceSpades.equals(new Card(Rank.ACE, Suit.SPADES)));
    }

    @Test
    void rejectsZeroChipSeatsAndOutOfBoundsConfig() {
        GameEngine engine = new GameEngine();
        GameConfig config = new GameConfig(5, 10, 6, 100);
        List<PlayerState> seats = Arrays.asList(
                new PlayerState("p1", 100),
                new PlayerState("p2", 100),
                new PlayerState("p3", 0));

        assertThrows(IllegalArgumentException.class,
                () -> engine.startNewHand(config, seats, 0, 7L, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new GameConfig(20, 10, 6, 100));
        assertThrows(IllegalArgumentException.class,
                () -> new GameConfig(5, 10, 24, 100));
    }

    private int totalChips(GameState state) {
        int sum = state.getPot().getTotalPot();
        for (PlayerState p : state.getPlayers()) {
            sum += p.getChips();
        }
        return sum;
    }
}
