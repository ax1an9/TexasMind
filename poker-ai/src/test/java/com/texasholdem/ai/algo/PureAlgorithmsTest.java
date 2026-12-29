package com.texasholdem.ai.algo;

import com.texasholdem.ai.AgentDecision;
import com.texasholdem.ai.BuiltinAgent;
import com.texasholdem.ai.CandidateAction;
import com.texasholdem.ai.SimpleHoldemAgent;
import com.texasholdem.core.engine.GameEngine;
import com.texasholdem.core.model.Action;
import com.texasholdem.core.model.ActionType;
import com.texasholdem.core.model.AllInAction;
import com.texasholdem.core.model.CallAction;
import com.texasholdem.core.model.Card;
import com.texasholdem.core.model.GameConfig;
import com.texasholdem.core.model.GamePhase;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;
import com.texasholdem.core.model.PotInfo;
import com.texasholdem.core.model.Rank;
import com.texasholdem.core.model.Suit;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class PureAlgorithmsTest {

    private GameState samplePreflopState(long seed) {
        GameEngine engine = new GameEngine();
        GameConfig config = new GameConfig(5, 10, 4, 1000);
        List<PlayerState> seats = Arrays.asList(
                new PlayerState("P1", 1000),
                new PlayerState("P2", 1000),
                new PlayerState("P3", 1000)
        );
        return engine.startNewHand(config, seats, 0, seed, 1);
    }

    @Test
    void sanitizerStripsOpponentCardsAndDeck() {
        GameState state = samplePreflopState(7L);
        PlayerState actor = state.getCurrentPlayer();
        GameState sanitized = GameStateSanitizer.sanitize(state, actor.getSeatId());

        assertTrue(sanitized.getDeck().isEmpty());
        for (PlayerState p : sanitized.getPlayers()) {
            if (p.getSeatId().equals(actor.getSeatId())) {
                assertEquals(2, p.getHoleCards().size());
            } else {
                assertTrue(p.getHoleCards().isEmpty(), "Opponent hole cards must be hidden");
            }
        }
    }

    @Test
    void legalActionGeneratorProducesOnlyEngineValidActions() {
        GameEngine engine = new GameEngine();
        GameState state = samplePreflopState(11L);
        PlayerState actor = state.getCurrentPlayer();
        List<Action> actions = LegalActionGenerator.generate(state, actor);

        assertFalse(actions.isEmpty());
        for (Action a : actions) {
            GameState next = engine.applyAction(state, a);
            assertNotNull(next);
        }
    }

    @Test
    void allPureAlgorithmsWorkOnSanitizedStateAndEmitValidTelemetry() {
        GameEngine engine = new GameEngine();
        GameState rawState = samplePreflopState(99L);
        PlayerState actor = rawState.getCurrentPlayer();
        GameState sanitized = GameStateSanitizer.sanitize(rawState, actor.getSeatId());
        PlayerState sanitizedSelf = sanitized.getCurrentPlayer();

        MccfrBlueprint bp = new MccfrTrainer().train(2000, 42L);
        assertTrue(bp.size() > 0);

        List<BuiltinAgent> agents = Arrays.<BuiltinAgent>asList(
                new SimpleHoldemAgent(),
                new MonteCarloAgent(80, 0.45d, new Random(1L)),
                new IsMctsAgent(4, 10, 120L, 1.414d, new Random(2L)),
                new MccfrAgent(bp, new Random(3L))
        );

        for (BuiltinAgent agent : agents) {
            AgentDecision decision = agent.decideWithMeta("test_hand", sanitized, sanitizedSelf);
            assertNotNull(decision);
            assertNotNull(decision.getAction());
            assertNotNull(decision.getAgentType());
            assertNotNull(decision.getSummary());
            assertFalse(decision.getCandidates().isEmpty(), "Candidates should be populated for " + decision.getAgentType());

            double probSum = 0.0d;
            for (CandidateAction c : decision.getCandidates()) {
                assertTrue(c.getProbability() >= 0.0d && c.getProbability() <= 1.0d);
                probSum += c.getProbability();
            }
            assertEquals(1.0d, probSum, 0.02d, "Candidate probabilities should sum to ~1 for " + decision.getAgentType());

            // Must be strictly legal on the real unsanitized GameEngine state
            GameState next = engine.applyAction(rawState, decision.getAction());
            assertNotNull(next);
        }
    }

    @Test
    void mccfrTrainerCoversBothIpAndOopPositions() {
        MccfrBlueprint bp = new MccfrTrainer().train(2000, 42L);
        int ipHits = 0;
        int oopHits = 0;
        for (int b = 0; b < MccfrAbstraction.NUM_BUCKETS; b++) {
            if (bp.getVisits("P|IP|b" + b) > 0) ipHits++;
            if (bp.getVisits("P|OOP|b" + b) > 0) oopHits++;
        }
        assertTrue(ipHits > 0, "Expected IP infosets to be trained");
        assertTrue(oopHits > 0, "Expected OOP infosets to be trained");
    }

    @Test
    void simpleHoldemAgentFoldsTrashWhenShortStacked() {
        PlayerState hero = new PlayerState("hero", 20)
                .resetForNewHand(Arrays.asList(new Card(Rank.SEVEN, Suit.CLUBS), new Card(Rank.TWO, Suit.DIAMONDS)));
        PlayerState villain = new PlayerState("villain", 200)
                .resetForNewHand(Arrays.asList(new Card(Rank.ACE, Suit.SPADES), new Card(Rank.ACE, Suit.HEARTS)));
        GameState state = new GameState(
                GamePhase.PRE_FLOP, Collections.<Card>emptyList(),
                Arrays.asList(hero, villain), PotInfo.empty(), Collections.<Action>emptyList(),
                1, 0, 50, 1, 1, Collections.<Card>emptyList(), 0, 10, 10);

        Action action = new SimpleHoldemAgent().decide(state, hero);
        assertEquals(ActionType.FOLD, action.getType());
    }

    @Test
    void cappedPlayerNeverEmitsRaiseOrOverCallAllInAcrossAllAgents() {
        GameEngine engine = new GameEngine();
        GameConfig config = new GameConfig(10, 20, 6, 200);
        List<PlayerState> seats = Arrays.asList(
                new PlayerState("P0", 200),
                new PlayerState("P1", 30),
                new PlayerState("P2", 200)
        );
        GameState state = engine.startNewHand(config, seats, 0, 42L, 1);
        state = engine.applyAction(state, new CallAction("P0"));
        state = engine.applyAction(state, new AllInAction("P1"));
        state = engine.applyAction(state, new CallAction("P2"));

        // Give P0 Pocket Aces so every aggressive agent strongly wants to raise
        List<PlayerState> boostedPlayers = Arrays.asList(
                state.getPlayers().get(0).withHoleCards(Arrays.asList(Card.of("As"), Card.of("Ah"))),
                state.getPlayers().get(1),
                state.getPlayers().get(2)
        );
        GameState cappedState = new GameState(
                state.getPhase(), state.getBoard(), boostedPlayers, state.getPot(), state.getActionHistory(),
                state.getDealerPosition(), state.getCurrentPlayerPosition(), state.getCurrentBet(),
                state.getHandNumber(), state.getRoundNumber(), state.getDeck(), state.getDeckIndex(),
                state.getBigBlind(), state.getMinRaiseIncrement(), state.getLastFullRaiseBet());

        PlayerState actor = cappedState.getCurrentPlayer();
        assertFalse(actor.canReopenRaise());

        List<Action> legal = LegalActionGenerator.generate(cappedState, actor);
        assertEquals(2, legal.size());
        for (Action a : legal) {
            assertTrue(a.getType() == ActionType.FOLD || a.getType() == ActionType.CALL);
            assertNotNull(engine.applyAction(cappedState, a));
        }

        Action[] slots = MccfrAbstraction.mapLegalSlots(cappedState, actor, true);
        assertNull(slots[MccfrAbstraction.SLOT_BET_SMALL]);
        assertNull(slots[MccfrAbstraction.SLOT_BET_MED]);
        assertNull(slots[MccfrAbstraction.SLOT_BET_OVER]);
        assertNull(slots[MccfrAbstraction.SLOT_ALL_IN]);

        GameState sanitized = GameStateSanitizer.sanitize(cappedState, actor.getSeatId());
        PlayerState sanitizedSelf = sanitized.getCurrentPlayer();
        MccfrBlueprint bp = new MccfrTrainer().train(500, 7L);
        List<BuiltinAgent> agents = Arrays.<BuiltinAgent>asList(
                new SimpleHoldemAgent(),
                new MonteCarloAgent(40, 0.45d, new Random(1L)),
                new IsMctsAgent(4, 10, 100L, 1.414d, new Random(2L)),
                new MccfrAgent(bp, new Random(3L))
        );
        for (BuiltinAgent agent : agents) {
            Action chosen = agent.decide(sanitized, sanitizedSelf);
            assertTrue(chosen.getType() == ActionType.FOLD || chosen.getType() == ActionType.CALL,
                    "Capped agent " + agent.getClass().getSimpleName() + " must not raise/all-in, got " + chosen.getType());
            assertNotNull(engine.applyAction(cappedState, chosen));
        }
    }
}
