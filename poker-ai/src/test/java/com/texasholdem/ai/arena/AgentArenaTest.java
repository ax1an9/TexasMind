package com.texasholdem.ai.arena;

import com.texasholdem.ai.BuiltinAgent;
import com.texasholdem.ai.SimpleHoldemAgent;
import com.texasholdem.ai.algo.IsMctsAgent;
import com.texasholdem.ai.algo.MccfrAgent;
import com.texasholdem.ai.algo.MccfrBlueprint;
import com.texasholdem.ai.algo.MccfrTrainer;
import com.texasholdem.ai.algo.MonteCarloAgent;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class AgentArenaTest {

    @Test
    void headsUpDuplicateMatchConservesChipsWithZeroIllegalActions() {
        Map<String, BuiltinAgent> contestants = new LinkedHashMap<String, BuiltinAgent>();
        contestants.put("simple", new SimpleHoldemAgent());
        contestants.put("monte_carlo", new MonteCarloAgent(60, 0.35d, new Random(10L)));

        ArenaConfig config = ArenaConfig.builder()
                .hands(40)
                .seed(123L)
                .duplicateDeals(true)
                .traceSampleCount(2)
                .build();

        ArenaResult result = new AgentArena().runMatch(contestants, config);
        assertEquals(40, result.getTotalHandsPlayed());
        assertEquals(2, result.getStats().size());

        long sumNet = 0L;
        for (ArenaResult.AgentStats s : result.getStats()) {
            assertEquals(40, s.getHandsPlayed());
            assertEquals(0, s.getIllegalActions(), "Zero illegal actions expected for " + s.getName());
            sumNet += s.getNetChips();
        }
        assertEquals(0L, sumNet, "Zero-sum net chips across all players");
        assertFalse(result.getTraceSamples().isEmpty());
        assertTrue(result.formatTable().contains("AgentArena Results"));
    }

    @Test
    void fourWayAllPureAlgorithmsMatchCompletesCleanly() {
        MccfrBlueprint blueprint = new MccfrTrainer().train(1500, 42L);

        Map<String, BuiltinAgent> contestants = new LinkedHashMap<String, BuiltinAgent>();
        contestants.put("simple", new SimpleHoldemAgent());
        contestants.put("monte_carlo", new MonteCarloAgent(50, 0.45d, new Random(1L)));
        contestants.put("mcts", new IsMctsAgent(3, 8, 40L, 1.414d, new Random(2L)));
        contestants.put("mccfr", new MccfrAgent(blueprint, new Random(3L)));

        ArenaConfig config = ArenaConfig.builder()
                .hands(24)
                .seed(77L)
                .duplicateDeals(false)
                .traceSampleCount(4)
                .build();

        ArenaResult result = new AgentArena().runMatch(contestants, config);
        assertEquals(24, result.getTotalHandsPlayed());
        assertEquals(4, result.getStats().size());

        long sumNet = 0L;
        for (ArenaResult.AgentStats s : result.getStats()) {
            assertEquals(0, s.getIllegalActions(), "Zero illegal actions expected for " + s.getName());
            sumNet += s.getNetChips();
        }
        assertEquals(0L, sumNet);
    }
}
