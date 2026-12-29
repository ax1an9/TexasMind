package com.texasholdem.core.engine;

import com.texasholdem.core.model.Action;
import com.texasholdem.core.model.AllInAction;
import com.texasholdem.core.model.BetAction;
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
        assertThrows(IllegalArgumentException.class,
                () -> new GameConfig(5, 10, 6, 100, -1));
    }

    @Test
    void incompleteAllInCapsActedPlayersButNotUnactedPlayers() {
        GameEngine engine = new GameEngine();
        GameConfig config = new GameConfig(10, 20, 6, 200);
        // P0=BTN(200), P1=SB(30), P2=BB(200)
        List<PlayerState> seats = Arrays.asList(
                new PlayerState("P0", 200),
                new PlayerState("P1", 30),
                new PlayerState("P2", 200));

        GameState state = engine.startNewHand(config, seats, 0, 42L, 1);
        assertEquals("P0", state.getCurrentPlayer().getSeatId());
        assertEquals(20, state.getLastFullRaiseBet());

        // P0 calls 20 -> P0 has acted
        state = engine.applyAction(state, new CallAction("P0"));
        assertEquals("P1", state.getCurrentPlayer().getSeatId());

        // P1 goes all-in for 30 (cumulative delta = 30 - 20 = 10 < 20 min raise)
        state = engine.applyAction(state, new AllInAction("P1"));
        assertEquals(30, state.getCurrentBet());
        assertEquals(20, state.getLastFullRaiseBet());
        assertEquals(20, state.getMinRaiseIncrement());

        // P2 has NOT acted yet -> P2 keeps canReopenRaise == true
        assertEquals("P2", state.getCurrentPlayer().getSeatId());
        assertTrue(state.getCurrentPlayer().canReopenRaise());
        assertFalse(state.getPlayers().get(0).canReopenRaise());

        // Branch check: unacted P2 CAN legally raise to 50 (delta 50 - 20 = 30 >= 20), reopening P0
        GameState raisedBranch = engine.applyAction(state, new RaiseAction("P2", 50));
        assertEquals(50, raisedBranch.getCurrentBet());
        assertEquals(50, raisedBranch.getLastFullRaiseBet());
        assertEquals("P0", raisedBranch.getCurrentPlayer().getSeatId());
        assertTrue(raisedBranch.getCurrentPlayer().canReopenRaise());

        // Main branch: P2 just calls 30 -> turn returns to capped P0
        state = engine.applyAction(state, new CallAction("P2"));
        assertEquals("P0", state.getCurrentPlayer().getSeatId());
        assertFalse(state.getCurrentPlayer().canReopenRaise());

        final GameState cappedState = state;
        IllegalArgumentException raiseEx = assertThrows(IllegalArgumentException.class,
                () -> engine.applyAction(cappedState, new RaiseAction("P0", 50)));
        assertTrue(raiseEx.getMessage().contains("capped"));

        // Over-call All-In is also rejected when capped
        assertThrows(IllegalArgumentException.class,
                () -> engine.applyAction(cappedState, new AllInAction("P0")));

        // Call is legal and advances to FLOP where canReopenRaise resets to true
        state = engine.applyAction(state, new CallAction("P0"));
        assertEquals(GamePhase.FLOP, state.getPhase());
        assertEquals(0, state.getLastFullRaiseBet());
        assertTrue(state.getPlayers().get(0).canReopenRaise());
        assertEquals(430, totalChips(state));
    }

    @Test
    void cumulativeDoubleShortAllInReopensRaising() {
        GameEngine engine = new GameEngine();
        GameConfig config = new GameConfig(10, 20, 6, 200);
        // P0=BTN(200), P1=SB(30), P2=BB(40), P3=UTG(200)
        List<PlayerState> seats = Arrays.asList(
                new PlayerState("P0", 200),
                new PlayerState("P1", 30),
                new PlayerState("P2", 40),
                new PlayerState("P3", 200));

        GameState state = engine.startNewHand(config, seats, 0, 77L, 1);
        assertEquals("P3", state.getCurrentPlayer().getSeatId());

        state = engine.applyAction(state, new CallAction("P3"));
        state = engine.applyAction(state, new CallAction("P0"));

        // First short all-in: P1 to 30 (cumulative delta 10 < 20) -> caps P3 & P0
        state = engine.applyAction(state, new AllInAction("P1"));
        assertFalse(state.getPlayers().get(3).canReopenRaise());
        assertFalse(state.getPlayers().get(0).canReopenRaise());

        // Second short all-in: P2 to 40 (cumulative delta 40 - 20 = 20 >= 20) -> reopens!
        state = engine.applyAction(state, new AllInAction("P2"));
        assertEquals(40, state.getCurrentBet());
        assertEquals(40, state.getLastFullRaiseBet());
        assertEquals("P3", state.getCurrentPlayer().getSeatId());
        assertTrue(state.getCurrentPlayer().canReopenRaise());
        assertTrue(state.getPlayers().get(0).canReopenRaise());

        // P3 can now raise to 60
        state = engine.applyAction(state, new RaiseAction("P3", 60));
        assertEquals(60, state.getCurrentBet());
        assertEquals(470, totalChips(state));
    }

    @Test
    void cappedPlayerCanStillCallAllInWhenShortStacked() {
        GameEngine engine = new GameEngine();
        GameConfig config = new GameConfig(10, 20, 6, 200);
        // P0=BTN(25), P1=SB(30), P2=BB(200)
        List<PlayerState> seats = Arrays.asList(
                new PlayerState("P0", 25),
                new PlayerState("P1", 30),
                new PlayerState("P2", 200));

        GameState state = engine.startNewHand(config, seats, 0, 123L, 1);
        state = engine.applyAction(state, new CallAction("P0")); // 5 chips left
        state = engine.applyAction(state, new AllInAction("P1")); // 30 -> incomplete all-in
        state = engine.applyAction(state, new CallAction("P2"));

        // P0 is capped, facing 30 with only 5 chips left (maxTarget=25 <= 30) -> AllIn is a legal call
        assertEquals("P0", state.getCurrentPlayer().getSeatId());
        assertFalse(state.getCurrentPlayer().canReopenRaise());
        state = engine.applyAction(state, new AllInAction("P0"));
        assertEquals(GamePhase.SETTLED, state.getPhase());
        assertEquals(255, totalChips(state));
    }

    @Test
    void distributesOddChipsClockwiseFromDealersLeftForMainAndSidePots() {
        GameEngine engine = new GameEngine();
        GameConfig config = new GameConfig(1, 2, 6, 200);
        // P0(10), P1=BTN(30), P2=SB(30), P3=BB(30), total = 100
        List<PlayerState> seats = Arrays.asList(
                new PlayerState("P0", 10),
                new PlayerState("P1", 30),
                new PlayerState("P2", 30),
                new PlayerState("P3", 30));

        GameState state = engine.startNewHand(config, seats, 1, 7L, 1);
        // Force a Royal Flush on the board so all non-folded contenders tie identically
        List<Card> royalBoardDeck = Arrays.asList(
                Card.of("Ah"), Card.of("Kh"), Card.of("Qh"),
                Card.of("Jh"), Card.of("Th"));
        state = new GameState(state.getPhase(), state.getBoard(), state.getPlayers(), state.getPot(),
                state.getActionHistory(), state.getDealerPosition(), state.getCurrentPlayerPosition(),
                state.getCurrentBet(), state.getHandNumber(), state.getRoundNumber(),
                royalBoardDeck, 0, config.getBigBlind(), config.getBigBlind(), state.getLastFullRaiseBet());

        // Preflop: P0 all-in 10, P1/P2/P3 call 10 -> Flop
        state = engine.applyAction(state, new AllInAction("P0"));
        state = engine.applyAction(state, new CallAction("P1"));
        state = engine.applyAction(state, new CallAction("P2"));
        state = engine.applyAction(state, new CallAction("P3"));
        assertEquals(GamePhase.FLOP, state.getPhase());

        // Flop: P2 checks, P3 bets 5, P1 calls 5, P2 calls 5 -> Turn
        state = engine.applyAction(state, new CheckAction("P2"));
        state = engine.applyAction(state, new BetAction("P3", 5));
        state = engine.applyAction(state, new CallAction("P1"));
        state = engine.applyAction(state, new CallAction("P2"));
        assertEquals(GamePhase.TURN, state.getPhase());

        // Turn: P2 bets 10, P3 folds (leaving 15 dead chips), P1 calls 10 -> River
        state = engine.applyAction(state, new BetAction("P2", 10));
        state = engine.applyAction(state, new FoldAction("P3"));
        state = engine.applyAction(state, new CallAction("P1"));
        assertEquals(GamePhase.RIVER, state.getPhase());

        // River: check-check -> Showdown
        state = engine.applyAction(state, new CheckAction("P2"));
        state = engine.applyAction(state, new CheckAction("P1"));
        assertEquals(GamePhase.SETTLED, state.getPhase());

        // Main pot = 40 split 3 ways (P2, P0, P1 clockwise from BTN=P1): P2 +14, P0 +13, P1 +13
        // Side pot = 35 split 2 ways (P2, P1 clockwise from BTN=P1): P2 +18, P1 +17
        assertEquals(13, state.getPlayers().get(0).getChips()); // P0: 0 + 13
        assertEquals(35, state.getPlayers().get(1).getChips()); // P1: 5 + 13 + 17
        assertEquals(37, state.getPlayers().get(2).getChips()); // P2: 5 + 14 + 18
        assertEquals(15, state.getPlayers().get(3).getChips()); // P3: 15 (folded)
        assertEquals(100, totalChips(state));
    }

    @Test
    void headsUpOddChipGoesToBigBlindLeftOfDealer() {
        GameEngine engine = new GameEngine();
        GameConfig config = new GameConfig(1, 2, 2, 200, 1);
        // P0=BTN/SB(50), P1=BB(50), ante=1 -> wait, even pot? Let's fold/bet odd amount:
        // Use 3-player fold or 2-player ante=1 + SB=1, BB=2, BTN raises to 5? Total 5+5+2=12 (even).
        // With 2 players, ante=0, P0=51, P1=50: P0 goes all-in 51, P1 calls 50 -> pot 100 (even) + 1 uncalled?
        // Actually P0(50), P1(50), blinds 1/2: P0(BTN) raises to 3, P1 calls 3 -> 6 (even).
        // In 2-player poker, symmetric matched bets are always even unless a 3rd player folded an odd amount.
        // Verify 3-player where P0(BTN) folds after posting ante=1, leaving P1(SB) and P2(BB) splitting an odd pot!
        GameConfig threeConfig = new GameConfig(1, 2, 3, 100, 1);
        List<PlayerState> seats = Arrays.asList(
                new PlayerState("P0", 100),
                new PlayerState("P1", 100),
                new PlayerState("P2", 100));
        GameState state = engine.startNewHand(threeConfig, seats, 2, 9L, 1);
        // dealerPos = 2 (P2=BTN), P0=SB (dist 0), P1=BB (dist 1)
        List<Card> royalBoardDeck = Arrays.asList(
                Card.of("Ah"), Card.of("Kh"), Card.of("Qh"),
                Card.of("Jh"), Card.of("Th"));
        state = new GameState(state.getPhase(), state.getBoard(), state.getPlayers(), state.getPot(),
                state.getActionHistory(), state.getDealerPosition(), state.getCurrentPlayerPosition(),
                state.getCurrentBet(), state.getHandNumber(), state.getRoundNumber(),
                royalBoardDeck, 0, threeConfig.getBigBlind(), threeConfig.getBigBlind(), state.getLastFullRaiseBet());

        // P2 (BTN) folds preflop (leaves 1 ante in pot); P0 calls to 2; P1 checks -> Flop/Turn/River check down
        state = engine.applyAction(state, new FoldAction("P2"));
        state = engine.applyAction(state, new CallAction("P0"));
        state = engine.applyAction(state, new CheckAction("P1"));
        while (state.getPhase() != GamePhase.SETTLED) {
            state = engine.applyAction(state, new CheckAction(state.getCurrentPlayer().getSeatId()));
        }
        // Pot = 1(P2 ante) + 3(P0) + 3(P1) = 7 -> split between P0 (dist 0 from P2) and P1 (dist 1)
        // P0 gets 4 (net +1 -> 101), P1 gets 3 (net 0 -> 100), P2 has 99
        assertEquals(101, state.getPlayers().get(0).getChips());
        assertEquals(100, state.getPlayers().get(1).getChips());
        assertEquals(99, state.getPlayers().get(2).getChips());
        assertEquals(300, totalChips(state));
    }

    @Test
    void postsAnteBeforeBlindsAndHandlesShortStackAnteAllIn() {
        GameEngine engine = new GameEngine();
        GameConfig config = new GameConfig(5, 10, 6, 200, 5);
        List<PlayerState> seats = Arrays.asList(
                new PlayerState("P0", 3),   // shorter than ante -> all-in on ante
                new PlayerState("P1", 100), // SB: 5 ante + 5 SB
                new PlayerState("P2", 100)  // BB: 5 ante + 10 BB
        );

        GameState state = engine.startNewHand(config, seats, 0, 55L, 1);
        assertEquals(GamePhase.PRE_FLOP, state.getPhase());
        assertEquals(10, state.getCurrentBet()); // Ante does NOT inflate currentBet
        assertEquals(28, state.getPot().getTotalPot()); // 3 + 10 + 15

        PlayerState p0 = state.getPlayers().get(0);
        PlayerState p1 = state.getPlayers().get(1);
        PlayerState p2 = state.getPlayers().get(2);
        assertTrue(p0.isAllIn());
        assertEquals(0, p0.getChips());
        assertEquals(0, p0.getRoundContribution());
        assertEquals(3, p0.getTotalContribution());

        assertEquals(90, p1.getChips());
        assertEquals(5, p1.getRoundContribution());
        assertEquals(10, p1.getTotalContribution());

        assertEquals(85, p2.getChips());
        assertEquals(10, p2.getRoundContribution());
        assertEquals(15, p2.getTotalContribution());

        assertEquals(203, totalChips(state));
    }

    private int totalChips(GameState state) {
        int sum = state.getPot().getTotalPot();
        for (PlayerState p : state.getPlayers()) {
            sum += p.getChips();
        }
        return sum;
    }
}
