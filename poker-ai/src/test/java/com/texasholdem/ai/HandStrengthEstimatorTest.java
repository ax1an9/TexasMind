package com.texasholdem.ai;

import com.texasholdem.core.model.Card;
import com.texasholdem.core.model.GamePhase;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;
import com.texasholdem.core.model.PotInfo;
import com.texasholdem.core.model.PotSlice;
import com.texasholdem.core.model.Rank;
import com.texasholdem.core.model.Suit;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HandStrengthEstimatorTest {

    private final HandStrengthEstimator estimator = new HandStrengthEstimator();
    private final HintAdvisor advisor = new HintAdvisor();

    private GameState stateWith(List<Card> board, List<Card> heroHole, int currentBet, int potTotal) {
        PlayerState hero = new PlayerState("hero", 200).withHoleCards(heroHole);
        PlayerState villain = new PlayerState("villain", 200);
        PotSlice mainPot = new PotSlice(potTotal, potTotal, Arrays.asList("hero", "villain"));
        return new GameState(
                GamePhase.FLOP,
                board,
                Arrays.asList(hero, villain),
                new PotInfo(mainPot, Collections.emptyList()),
                Collections.emptyList(),
                0,
                0,
                currentBet,
                1,
                1,
                Collections.emptyList(),
                0,
                2,
                2,
                currentBet);
    }

    @Test
    void boardOnlyPairIsNotReportedAsRealOnePair() {
        List<Card> board = Arrays.asList(
                new Card(Rank.ACE, Suit.HEARTS),
                new Card(Rank.ACE, Suit.CLUBS),
                new Card(Rank.JACK, Suit.CLUBS));
        List<Card> heroHole = Arrays.asList(
                new Card(Rank.EIGHT, Suit.CLUBS),
                new Card(Rank.TWO, Suit.HEARTS));

        GameState state = stateWith(board, heroHole, 7, 20);
        HandStrengthEstimator.Estimate est = estimator.estimate(state, state.getPlayers().get(0));

        assertEquals("Board Pair (High Card)", est.getHandRankName());
        assertEquals(0.12d, est.getStrength(), 1e-6);

        HintResult hint = advisor.analyze(state, state.getPlayers().get(0));
        assertEquals("FOLD", hint.getSuggestedAction());
        assertEquals("Board Pair (High Card)", hint.getHandRankName());
    }

    @Test
    void heroConnectedPairAndPocketPairRemainOnePair() {
        List<Card> board = Arrays.asList(
                new Card(Rank.JACK, Suit.HEARTS),
                new Card(Rank.TWO, Suit.HEARTS),
                new Card(Rank.ACE, Suit.HEARTS));
        List<Card> connected = Arrays.asList(
                new Card(Rank.ACE, Suit.DIAMONDS),
                new Card(Rank.SIX, Suit.DIAMONDS));
        GameState s1 = stateWith(board, connected, 0, 10);
        HandStrengthEstimator.Estimate e1 = estimator.estimate(s1, s1.getPlayers().get(0));
        assertEquals("One Pair", e1.getHandRankName());
        assertEquals(0.30d, e1.getStrength(), 1e-6);

        List<Card> pocket = Arrays.asList(
                new Card(Rank.THREE, Suit.CLUBS),
                new Card(Rank.THREE, Suit.SPADES));
        GameState s2 = stateWith(board, pocket, 0, 10);
        HandStrengthEstimator.Estimate e2 = estimator.estimate(s2, s2.getPlayers().get(0));
        assertEquals("One Pair", e2.getHandRankName());
        assertEquals(0.30d, e2.getStrength(), 1e-6);
    }

    @Test
    void boardOnlyTwoPairAndBoardTripsAreFlaggedAsBoardMade() {
        List<Card> twoPairBoard = Arrays.asList(
                new Card(Rank.ACE, Suit.HEARTS),
                new Card(Rank.ACE, Suit.CLUBS),
                new Card(Rank.JACK, Suit.CLUBS),
                new Card(Rank.JACK, Suit.DIAMONDS));
        List<Card> junk = Arrays.asList(
                new Card(Rank.EIGHT, Suit.CLUBS),
                new Card(Rank.TWO, Suit.HEARTS));
        GameState s1 = stateWith(twoPairBoard, junk, 0, 10);
        HandStrengthEstimator.Estimate e1 = estimator.estimate(s1, s1.getPlayers().get(0));
        assertEquals("Board Two Pair (High Card)", e1.getHandRankName());
        assertEquals(0.12d, e1.getStrength(), 1e-6);

        List<Card> tripsBoard = Arrays.asList(
                new Card(Rank.SEVEN, Suit.SPADES),
                new Card(Rank.SEVEN, Suit.DIAMONDS),
                new Card(Rank.SEVEN, Suit.CLUBS));
        List<Card> nonSeven = Arrays.asList(
                new Card(Rank.QUEEN, Suit.CLUBS),
                new Card(Rank.NINE, Suit.HEARTS));
        GameState s2 = stateWith(tripsBoard, nonSeven, 0, 10);
        HandStrengthEstimator.Estimate e2 = estimator.estimate(s2, s2.getPlayers().get(0));
        assertEquals("Board Trips (High Card)", e2.getHandRankName());
        assertEquals(0.12d, e2.getStrength(), 1e-6);

        List<Card> realTwoPairHole = Arrays.asList(
                new Card(Rank.JACK, Suit.SPADES),
                new Card(Rank.TWO, Suit.HEARTS));
        List<Card> singlePairedBoard = Arrays.asList(
                new Card(Rank.ACE, Suit.HEARTS),
                new Card(Rank.ACE, Suit.CLUBS),
                new Card(Rank.JACK, Suit.CLUBS));
        GameState s3 = stateWith(singlePairedBoard, realTwoPairHole, 0, 10);
        HandStrengthEstimator.Estimate e3 = estimator.estimate(s3, s3.getPlayers().get(0));
        assertEquals("Two Pair", e3.getHandRankName());
        assertEquals(0.44d, e3.getStrength(), 1e-6);
    }
}
