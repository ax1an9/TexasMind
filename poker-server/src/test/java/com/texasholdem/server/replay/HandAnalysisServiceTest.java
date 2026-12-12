package com.texasholdem.server.replay;

import com.texasholdem.ai.AgentRegistry;
import com.texasholdem.ai.BuiltinAgent;
import com.texasholdem.ai.SimpleHoldemAgent;
import com.texasholdem.ai.algo.MonteCarloAgent;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class HandAnalysisServiceTest {

    @Test
    void analyzesEveryHumanStepWithSanitizedStateAndValidGrades() {
        Map<String, BuiltinAgent> map = new LinkedHashMap<>();
        map.put("simple", new SimpleHoldemAgent());
        map.put("monte_carlo", new MonteCarloAgent(60, 0.4d, new Random(42L)));
        AgentRegistry registry = new AgentRegistry(map, "simple");

        HandAnalysisService service = new HandAnalysisService(registry);

        HandRecord hand = new HandRecord();
        hand.setHandNumber(1);
        hand.setDealerSeatId("alice");
        hand.setSmallBlind(5);
        hand.setBigBlind(10);

        Map<String, Integer> starting = new LinkedHashMap<>();
        starting.put("alice", 1000);
        starting.put("Bot_1", 1000);
        hand.setStartingChips(starting);

        Map<String, List<String>> holes = new LinkedHashMap<>();
        holes.put("alice", Arrays.asList("14S", "14H")); // Pocket Aces
        holes.put("Bot_1", Arrays.asList("7C", "2D"));
        hand.setHoleCards(holes);
        hand.setBoard(Arrays.asList("14D", "9S", "4C", "2H", "10S"));

        ActionRecord a1 = new ActionRecord();
        a1.setSeatId("alice");
        a1.setActionType("CALL");
        a1.setAmount(0);
        a1.setPhase("PRE_FLOP");

        ActionRecord a2 = new ActionRecord();
        a2.setSeatId("Bot_1");
        a2.setActionType("CHECK");
        a2.setAmount(0);
        a2.setPhase("PRE_FLOP");

        ActionRecord a3 = new ActionRecord();
        a3.setSeatId("Bot_1");
        a3.setActionType("CHECK");
        a3.setAmount(0);
        a3.setPhase("FLOP");

        ActionRecord a4 = new ActionRecord();
        a4.setSeatId("alice");
        a4.setActionType("BET");
        a4.setAmount(20);
        a4.setPhase("FLOP");

        ActionRecord a5 = new ActionRecord();
        a5.setSeatId("Bot_1");
        a5.setActionType("FOLD");
        a5.setAmount(0);
        a5.setPhase("FLOP");

        hand.setActions(Arrays.asList(a1, a2, a3, a4, a5));

        HandAnalysisResult res = service.analyzeHand("room_1_100", hand, "alice", "monte_carlo");
        assertEquals("monte_carlo", res.getAgentType());
        assertEquals("alice", res.getTargetSeatId());
        assertEquals(2, res.getSteps().size());

        HandAnalysisResult.StepAnalysis step1 = res.getSteps().get(0);
        assertEquals(1, step1.getStepIndex());
        assertEquals("PRE_FLOP", step1.getPhase());
        assertNotNull(step1.getGrade());
        assertNotNull(step1.getAiRecommendation());
        assertFalse(step1.getAiRecommendation().getCandidates().isEmpty());

        HandAnalysisResult.StepAnalysis step2 = res.getSteps().get(1);
        assertEquals(4, step2.getStepIndex());
        assertEquals("FLOP", step2.getPhase());
        assertNotNull(step2.getAiRecommendation().getMetrics());
        assertTrue(step2.getAiRecommendation().getMetrics().getEquity() > 0.85d,
                "Top set of Aces on A-9-4 flop should have >85% equity");
    }
}
