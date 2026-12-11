package com.texasholdem.server.stats;

import com.texasholdem.core.model.*;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StatsCalculatorTest {

    @Test
    void computesWsdAndPreflopStatsAccurately() {
        PlayerState p1 = new PlayerState("p1", 250);
        PlayerState p2 = new PlayerState("p2", 150);

        Action preflopRaise = new RaiseAction("p1", 20);
        preflopRaise.setPhase(GamePhase.PRE_FLOP);
        Action preflopCall = new CallAction("p2");
        preflopCall.setPhase(GamePhase.PRE_FLOP);
        Action flopBet = new BetAction("p1", 30);
        flopBet.setPhase(GamePhase.FLOP);
        Action flopCall = new CallAction("p2");
        flopCall.setPhase(GamePhase.FLOP);

        List<Action> history = Arrays.asList(preflopRaise, preflopCall, flopBet, flopCall);
        GameState settled = new GameState(GamePhase.SETTLED, Collections.emptyList(),
                Arrays.asList(p1, p2), PotInfo.empty(), history, 0, -1, 0, 1, 2,
                Collections.emptyList(), 0, 10, 10);

        StatsCalculator.HandStatsUpdate p1Stats = StatsCalculator.analyzeHand(settled, "p1", +50);
        assertTrue(p1Stats.isVpip());
        assertTrue(p1Stats.isPfr());
        assertTrue(p1Stats.isReachedShowdown());
        assertTrue(p1Stats.isWonAtShowdown());
        assertEquals(1, p1Stats.getAggressiveActions());
        assertEquals(1, p1Stats.getPostFlopActions());

        StatsCalculator.HandStatsUpdate p2Stats = StatsCalculator.analyzeHand(settled, "p2", -50);
        assertTrue(p2Stats.isVpip());
        assertFalse(p2Stats.isPfr());
        assertTrue(p2Stats.isReachedShowdown());
        assertFalse(p2Stats.isWonAtShowdown());
    }

    @Test
    void ringBufferEvictsOldestHandAccurately() {
        PlayerStatsService service = new PlayerStatsService(null);
        PlayerProfile.StatsWindow recent = new PlayerProfile.StatsWindow();
        recent.setWindowSize(2);

        StatsCalculator.HandStatsUpdate vpipHand = new StatsCalculator.HandStatsUpdate();
        vpipHand.setVpip(true);
        StatsCalculator.HandStatsUpdate foldHand = new StatsCalculator.HandStatsUpdate();
        foldHand.setVpip(false);

        service.applyUpdate(recent, vpipHand, "h1", true);
        service.applyUpdate(recent, foldHand, "h2", true);
        assertEquals(2, recent.getHandsPlayed());
        assertEquals(0.5, recent.getVpip().getValue(), 1e-6);

        // 3rd hand evicts h1 (vpip=true), leaving h2 (false) and h3 (false)
        service.applyUpdate(recent, foldHand, "h3", true);
        assertEquals(2, recent.getHandsPlayed());
        assertEquals(0.0, recent.getVpip().getValue(), 1e-6);
    }
}
