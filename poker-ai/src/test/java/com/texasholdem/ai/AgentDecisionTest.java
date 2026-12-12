package com.texasholdem.ai;

import com.texasholdem.core.model.CallAction;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

class AgentDecisionTest {

    @Test
    void builderPopulatesStructuredV2TelemetryAndIsImmutable() {
        AgentDecision d = AgentDecision.builder(new CallAction("Bot_1"), "mccfr")
                .summary("MCCFR mixed strategy call")
                .confidence(0.62d)
                .latencyMs(4L)
                .metrics(0.58d, 0.33d, 1.45d, 15000)
                .addCandidate(new CandidateAction("CALL", 0, 0.62d, 1.45d))
                .addCandidate(new CandidateAction("FOLD", 0, 0.38d, 0.0d))
                .detail("handBucket", 5)
                .build();

        assertEquals("mccfr", d.getAgentType());
        assertEquals("mccfr", d.getExecutionPath());
        assertEquals("MCCFR mixed strategy call", d.getSummary());
        assertEquals("MCCFR mixed strategy call", d.getReasoning());
        assertNotNull(d.getMetrics());
        assertEquals(0.58d, d.getMetrics().getEquity(), 1e-6d);
        assertEquals(15000, d.getMetrics().getSimulations().intValue());
        assertEquals(2, d.getCandidates().size());
        assertEquals(5, d.getDetails().get("handBucket"));

        assertThrows(UnsupportedOperationException.class, () ->
                d.getCandidates().add(new CandidateAction("FOLD", 0, 0.0d, null)));
        assertThrows(UnsupportedOperationException.class, () ->
                d.getDetails().put("x", "y"));
    }

    @Test
    void v1ConstructorRemainsBackwardCompatible() {
        AgentDecision d = new AgentDecision(new CallAction("Bot_1"), "LLM thought", "react", 0.8d, 120L);
        assertEquals("react", d.getAgentType());
        assertEquals("LLM thought", d.getReasoning());
        assertEquals("LLM thought", d.getSummary());
        assertNull(d.getMetrics());
        assertEquals(Collections.emptyList(), d.getCandidates());
        assertEquals(Collections.emptyMap(), d.getDetails());
    }
}
