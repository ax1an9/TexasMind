package com.texasholdem.ai.algo;

import com.texasholdem.ai.AgentDecision;
import com.texasholdem.ai.CandidateAction;
import com.texasholdem.core.model.*;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class BoardTextureAnalyzerTest {

    @Test
    void detectsDryWetPairedBoardsAndDraws() {
        List<Card> dryBoard = Arrays.asList(
                new Card(Rank.KING, Suit.SPADES),
                new Card(Rank.SEVEN, Suit.HEARTS),
                new Card(Rank.TWO, Suit.CLUBS));
        List<Card> heroAirWithAce = Arrays.asList(
                new Card(Rank.ACE, Suit.DIAMONDS),
                new Card(Rank.FIVE, Suit.CLUBS));
        BoardTextureAnalyzer.Analysis dry = BoardTextureAnalyzer.analyze(heroAirWithAce, dryBoard, GamePhase.FLOP);
        assertEquals(BoardTextureAnalyzer.BoardTexture.DRY, dry.getTexture());
        assertEquals(BoardTextureAnalyzer.DrawType.NONE, dry.getDrawType());
        assertTrue(dry.hasBlocker());

        List<Card> wetBoard = Arrays.asList(
                new Card(Rank.JACK, Suit.HEARTS),
                new Card(Rank.TEN, Suit.HEARTS),
                new Card(Rank.FOUR, Suit.SPADES));
        List<Card> comboDrawHero = Arrays.asList(
                new Card(Rank.NINE, Suit.HEARTS),
                new Card(Rank.EIGHT, Suit.HEARTS));
        BoardTextureAnalyzer.Analysis wet = BoardTextureAnalyzer.analyze(comboDrawHero, wetBoard, GamePhase.FLOP);
        assertEquals(BoardTextureAnalyzer.BoardTexture.WET, wet.getTexture());
        assertEquals(BoardTextureAnalyzer.DrawType.COMBO_DRAW, wet.getDrawType());
        assertTrue(wet.getDrawEquityBonus() >= 0.20d);
    }

    @Test
    void monteCarloAgentAllocatesNonZeroBluffProbabilityWithRiverBlocker() {
        List<Card> riverBoard = Arrays.asList(
                new Card(Rank.KING, Suit.HEARTS),
                new Card(Rank.NINE, Suit.HEARTS),
                new Card(Rank.FIVE, Suit.HEARTS),
                new Card(Rank.TWO, Suit.CLUBS),
                new Card(Rank.SEVEN, Suit.DIAMONDS));
        // Hero holds Ace of Hearts (nut flush blocker) + 3 of Spades -> pure air, zero showdown value
        // Real river state: roundContribution is 0 (new street), totalContribution is 100 each (pot = 200), currentBet = 0
        PlayerState hero = new PlayerState("hero", 1000).rebuild(
                900,
                Arrays.asList(new Card(Rank.ACE, Suit.HEARTS), new Card(Rank.THREE, Suit.SPADES)),
                false, false, 0, 100, false);
        PlayerState opp = new PlayerState("opp", 1000).rebuild(
                900, Collections.<Card>emptyList(),
                false, false, 0, 100, false);
        List<PlayerState> players = Arrays.asList(hero, opp);
        PotInfo pot = PotInfo.fromPlayers(players);

        GameState riverState = new GameState(GamePhase.RIVER, riverBoard, players, pot,
                Collections.<Action>emptyList(), 0, 0, 0, 1, 4, Collections.<Card>emptyList(), 0, 10, 10);

        MonteCarloAgent mc = new MonteCarloAgent(150, 0.45d, new Random(7L));
        AgentDecision decision = mc.decideWithMeta("bluff_test", riverState, hero);

        double totalBetProb = 0.0d;
        for (CandidateAction c : decision.getCandidates()) {
            if ("BET".equals(c.getActionType())) {
                totalBetProb += c.getProbability();
            }
        }
        assertTrue(totalBetProb >= 0.14d, "Expected non-zero polarized bluff frequency on river with nut blocker, got " + totalBetProb);
        assertNotNull(decision.getDetails().get("intent"));
    }
}
