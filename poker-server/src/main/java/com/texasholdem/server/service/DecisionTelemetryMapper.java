package com.texasholdem.server.service;

import com.texasholdem.ai.AgentDecision;
import com.texasholdem.ai.CandidateAction;
import com.texasholdem.ai.DecisionMetrics;
import com.texasholdem.common.protocol.GameResultMessage;
import com.texasholdem.core.model.Action;
import com.texasholdem.core.model.GamePhase;
import com.texasholdem.server.replay.ActionRecord;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Maps domain {@link AgentDecision} telemetry into protocol DTOs ({@link GameResultMessage.AiDecisionView})
 * and replay persistence records ({@link ActionRecord}).
 */
public final class DecisionTelemetryMapper {
    private DecisionTelemetryMapper() {
    }

    public static GameResultMessage.AiDecisionView toView(String seatId, Action action,
                                                          GamePhase fallbackPhase, AgentDecision decision) {
        GameResultMessage.AiDecisionView view = new GameResultMessage.AiDecisionView();
        view.setSeatId(seatId);
        view.setActionType(action.getType().name());
        view.setAmount(action.getAmount());
        GamePhase phase = action.getPhase() != null ? action.getPhase() : fallbackPhase;
        view.setPhase(phase != null ? phase.name() : null);

        if (decision != null) {
            view.setAgentType(decision.getAgentType());
            view.setExecutionPath(decision.getExecutionPath());
            view.setConfidence(decision.getConfidence());
            view.setLatencyMs(decision.getLatencyMs());
            view.setSummary(decision.getSummary());
            view.setReasoning(decision.getReasoning());
            view.setMetrics(toMetricsView(decision.getMetrics()));
            view.setCandidates(toCandidateViews(decision.getCandidates()));
            if (decision.getDetails() != null && !decision.getDetails().isEmpty()) {
                view.setDetails(new LinkedHashMap<String, Object>(decision.getDetails()));
            }
        }
        return view;
    }

    public static void populateActionRecord(ActionRecord ar, AgentDecision decision) {
        if (ar == null || decision == null) {
            return;
        }
        ar.setAgentType(decision.getAgentType());
        ar.setSummary(decision.getSummary());
        ar.setReasoning(decision.getReasoning());
        ar.setExecutionPath(decision.getExecutionPath());
        ar.setConfidence(decision.getConfidence());
        ar.setLatencyMs(decision.getLatencyMs());
        ar.setMetrics(toMetricsView(decision.getMetrics()));
        ar.setCandidates(toCandidateViews(decision.getCandidates()));
        if (decision.getDetails() != null && !decision.getDetails().isEmpty()) {
            ar.setDetails(new LinkedHashMap<String, Object>(decision.getDetails()));
        }
    }

    public static GameResultMessage.MetricsView toMetricsView(DecisionMetrics metrics) {
        if (metrics == null || metrics.isEmpty()) {
            return null;
        }
        GameResultMessage.MetricsView mv = new GameResultMessage.MetricsView();
        mv.setEquity(metrics.getEquity());
        mv.setPotOdds(metrics.getPotOdds());
        mv.setEv(metrics.getEv());
        mv.setSimulations(metrics.getSimulations());
        return mv;
    }

    public static List<GameResultMessage.CandidateView> toCandidateViews(List<CandidateAction> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        List<GameResultMessage.CandidateView> list = new ArrayList<GameResultMessage.CandidateView>(candidates.size());
        for (CandidateAction c : candidates) {
            GameResultMessage.CandidateView cv = new GameResultMessage.CandidateView();
            cv.setActionType(c.getActionType());
            cv.setAmount(c.getAmount());
            cv.setProbability(c.getProbability());
            cv.setEv(c.getEv());
            list.add(cv);
        }
        return list;
    }
}
