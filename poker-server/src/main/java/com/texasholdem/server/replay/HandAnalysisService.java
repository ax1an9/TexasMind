package com.texasholdem.server.replay;

import com.texasholdem.ai.AgentDecision;
import com.texasholdem.ai.AgentRegistry;
import com.texasholdem.ai.BuiltinAgent;
import com.texasholdem.ai.CandidateAction;
import com.texasholdem.ai.algo.GameStateSanitizer;
import com.texasholdem.ai.algo.MonteCarloAgent;
import com.texasholdem.core.engine.GameEngine;
import com.texasholdem.core.model.*;
import com.texasholdem.server.service.DecisionTelemetryMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.Semaphore;

/**
 * Reconstructs a saved {@link HandRecord} step-by-step through {@code poker-core}'s
 * {@link GameEngine} and evaluates each decision made by a target player from the
 * perspective of a pure-domain AI coach (using {@link GameStateSanitizer} so the coach
 * never peeks at opponent hole cards or future board cards).
 */
@Service
public class HandAnalysisService {
    private static final Logger log = LoggerFactory.getLogger(HandAnalysisService.class);
    public static final Set<String> ALLOWED_COACH_TYPES = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList("monte_carlo", "mccfr", "mcts", "simple")));
    private static final int MAX_CACHE_ENTRIES = 256;

    private final AgentRegistry agentRegistry;
    private final GameEngine engine = new GameEngine();
    private final Semaphore concurrencyLimit = new Semaphore(4);
    private final Map<String, HandAnalysisResult> analysisCache = Collections.synchronizedMap(
            new LinkedHashMap<String, HandAnalysisResult>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, HandAnalysisResult> eldest) {
                    return size() > MAX_CACHE_ENTRIES;
                }
            });

    public HandAnalysisService(AgentRegistry agentRegistry) {
        this.agentRegistry = agentRegistry;
    }

    public boolean isAllowedCoachType(String agentType) {
        return agentType != null && ALLOWED_COACH_TYPES.contains(agentType);
    }

    public HandAnalysisResult analyzeHand(String sessionId, HandRecord hand,
                                          String targetSeatId, String requestedAgentType) {
        String agentType = normalizeCoachType(requestedAgentType);
        String cacheKey = sessionId + ":" + hand.getHandNumber() + ":" + targetSeatId + ":" + agentType;
        HandAnalysisResult cached = analysisCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        if (!concurrencyLimit.tryAcquire()) {
            throw new IllegalStateException("Analysis capacity reached; please retry shortly");
        }
        try {
            HandAnalysisResult computed = computeAnalysis(sessionId, hand, targetSeatId, agentType);
            analysisCache.put(cacheKey, computed);
            return computed;
        } finally {
            concurrencyLimit.release();
        }
    }

    private HandAnalysisResult computeAnalysis(String sessionId, HandRecord hand,
                                               String targetSeatId, String agentType) {
        BuiltinAgent coach = agentRegistry.getOrDefault(agentType);

        HandAnalysisResult result = new HandAnalysisResult();
        result.setSessionId(sessionId);
        result.setHandNumber(hand.getHandNumber());
        result.setTargetSeatId(targetSeatId);
        result.setAgentType(agentType);

        Map<String, Integer> gradeCounts = new LinkedHashMap<>();
        gradeCounts.put("BEST", 0);
        gradeCounts.put("GOOD", 0);
        gradeCounts.put("INACCURACY", 0);
        gradeCounts.put("MISTAKE", 0);
        result.setGradeCounts(gradeCounts);

        GameState state = reconstructInitialState(hand);
        if (state == null || hand.getActions() == null || hand.getActions().isEmpty()) {
            return result;
        }

        double totalEvLoss = 0.0d;
        List<ActionRecord> actions = hand.getActions();

        for (int i = 0; i < actions.size(); i++) {
            if (state.getPhase() == GamePhase.SETTLED) {
                break;
            }
            ActionRecord ar = actions.get(i);
            PlayerState current = state.getCurrentPlayer();
            if (current == null) {
                break;
            }

            if (targetSeatId.equals(ar.getSeatId()) && current.getSeatId().equals(targetSeatId)) {
                GameState sanitized = GameStateSanitizer.sanitize(state, targetSeatId);
                PlayerState sanitizedSelf = findPlayer(sanitized, targetSeatId);
                if (sanitizedSelf != null) {
                    AgentDecision decision = coach.decideWithMeta(
                            "analyze_" + sessionId + "_" + hand.getHandNumber() + "_" + (i + 1),
                            sanitized, sanitizedSelf);
                    HandAnalysisResult.StepAnalysis step = evaluateStep(i + 1, ar, state.getPhase(), decision);
                    result.getSteps().add(step);
                    if (step.getEvLossBb() != null && step.getEvLossBb() > 0.0d) {
                        totalEvLoss += step.getEvLossBb();
                    }
                    gradeCounts.put(step.getGrade(), gradeCounts.getOrDefault(step.getGrade(), 0) + 1);
                }
            }

            Action coreAction = toCoreAction(ar);
            if (coreAction == null) {
                break;
            }
            try {
                state = engine.applyAction(state, coreAction);
            } catch (IllegalArgumentException | IllegalStateException e) {
                log.debug("Replay reconstruction stopped at hand {} step {}: {}",
                        hand.getHandNumber(), i + 1, e.getMessage());
                break;
            }
        }

        result.setTotalEvLossBb(round2(totalEvLoss));
        return result;
    }

    private String normalizeCoachType(String requested) {
        if (requested != null && ALLOWED_COACH_TYPES.contains(requested) && agentRegistry.contains(requested)) {
            return requested;
        }
        if (agentRegistry.contains(MonteCarloAgent.AGENT_TYPE)) {
            return MonteCarloAgent.AGENT_TYPE;
        }
        return agentRegistry.getDefaultType();
    }

    private HandAnalysisResult.StepAnalysis evaluateStep(int stepIndex, ActionRecord actual,
                                                         GamePhase phase, AgentDecision decision) {
        HandAnalysisResult.StepAnalysis step = new HandAnalysisResult.StepAnalysis();
        step.setStepIndex(stepIndex);
        step.setSeatId(actual.getSeatId());
        step.setPhase(actual.getPhase() != null ? actual.getPhase() : phase.name());
        step.setActualActionType(actual.getActionType());
        step.setActualAmount(actual.getAmount());

        Action recAction = decision.getAction();
        step.setRecommendedActionType(recAction != null ? recAction.getType().name() : null);
        step.setRecommendedAmount(recAction != null ? recAction.getAmount() : 0);
        if (recAction != null) {
            step.setAiRecommendation(DecisionTelemetryMapper.toView(
                    actual.getSeatId(), recAction, phase, decision));
        }

        List<CandidateAction> candidates = decision.getCandidates() != null
                ? decision.getCandidates() : Collections.emptyList();
        CandidateAction bestEvCand = null;
        CandidateAction matched = findClosestCandidate(candidates, actual.getActionType(), actual.getAmount());

        for (CandidateAction c : candidates) {
            if (c.getEv() != null && (bestEvCand == null || c.getEv() > bestEvCand.getEv())) {
                bestEvCand = c;
            }
        }

        Double evLossBb = null;
        if (bestEvCand != null && matched != null && matched.getEv() != null) {
            evLossBb = Math.max(0.0d, round2(bestEvCand.getEv() - matched.getEv()));
        }
        Double actualProb = matched != null ? Double.valueOf(round4(matched.getProbability())) : null;

        step.setEvLossBb(evLossBb);
        step.setActualActionProb(actualProb);
        step.setGrade(classifyGrade(actual, recAction, evLossBb, actualProb));
        return step;
    }

    private String classifyGrade(ActionRecord actual, Action recAction, Double evLossBb, Double actualProb) {
        boolean exactMatch = recAction != null && recAction.getType().name().equals(actual.getActionType());
        if (evLossBb != null) {
            if (exactMatch || evLossBb <= 0.25d) return "BEST";
            if (evLossBb <= 1.0d) return "GOOD";
            if (evLossBb <= 2.5d) return "INACCURACY";
            return "MISTAKE";
        }
        if (actualProb != null) {
            if (exactMatch || actualProb >= 0.35d) return "BEST";
            if (actualProb >= 0.15d) return "GOOD";
            if (actualProb >= 0.05d) return "INACCURACY";
            return "MISTAKE";
        }
        return exactMatch ? "BEST" : "INACCURACY";
    }

    private CandidateAction findClosestCandidate(List<CandidateAction> candidates, String actionType, int amount) {
        if (candidates == null || candidates.isEmpty() || actionType == null) {
            return null;
        }
        CandidateAction best = null;
        int bestDiff = Integer.MAX_VALUE;
        for (CandidateAction c : candidates) {
            if (actionType.equals(c.getActionType())) {
                int diff = Math.abs(c.getAmount() - amount);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    best = c;
                }
            }
        }
        if (best != null) {
            return best;
        }
        // Treat BET/RAISE/ALL_IN as compatible aggressive family if exact sizing wasn't in discrete abstraction
        if ("BET".equals(actionType) || "RAISE".equals(actionType)) {
            for (CandidateAction c : candidates) {
                if ("BET".equals(c.getActionType()) || "RAISE".equals(c.getActionType()) || "ALL_IN".equals(c.getActionType())) {
                    int diff = Math.abs(c.getAmount() - amount);
                    if (diff < bestDiff) {
                        bestDiff = diff;
                        best = c;
                    }
                }
            }
        }
        return best;
    }

    private GameState reconstructInitialState(HandRecord hand) {
        Map<String, Integer> startingChips = hand.getStartingChips();
        Map<String, List<String>> holeCardsMap = hand.getHoleCards();
        // holeCards preserves the exact GameState.players() seat order (LinkedHashMap in ReplayRecorder),
        // whereas legacy startingChips was serialized from a HashMap with arbitrary key order.
        List<String> seatOrder;
        if (holeCardsMap != null && holeCardsMap.size() >= 2) {
            seatOrder = new ArrayList<>(holeCardsMap.keySet());
        } else if (startingChips != null && startingChips.size() >= 2) {
            seatOrder = new ArrayList<>(startingChips.keySet());
        } else {
            return null;
        }

        int n = seatOrder.size();
        int dealerPos = Math.max(0, seatOrder.indexOf(hand.getDealerSeatId()));
        int sb = hand.getSmallBlind() > 0 ? hand.getSmallBlind() : 5;
        int bb = hand.getBigBlind() > 0 ? hand.getBigBlind() : sb * 2;

        Set<Card> usedCards = new HashSet<>();
        List<PlayerState> players = new ArrayList<>(n);
        for (String seatId : seatOrder) {
            int chips = startingChips != null ? startingChips.getOrDefault(seatId, 1000) : 1000;
            List<Card> hole = parseCards(holeCardsMap != null ? holeCardsMap.get(seatId) : null);
            usedCards.addAll(hole);
            players.add(new PlayerState(seatId, chips).resetForNewHand(hole));
        }

        int sbIdx = (n == 2) ? dealerPos : (dealerPos + 1) % n;
        int bbIdx = (n == 2) ? (dealerPos + 1) % n : (sbIdx + 1) % n;
        int firstToAct = (n == 2) ? sbIdx : (bbIdx + 1) % n;

        players.set(sbIdx, postBlind(players.get(sbIdx), sb));
        players.set(bbIdx, postBlind(players.get(bbIdx), bb));
        players.set(sbIdx, players.get(sbIdx).withActedThisRound(false));
        players.set(bbIdx, players.get(bbIdx).withActedThisRound(false));

        int currentBet = Math.max(
                players.get(sbIdx).getRoundContribution(),
                players.get(bbIdx).getRoundContribution());
        PotInfo pot = PotInfo.fromPlayers(players);

        if (!players.get(firstToAct).canAct()) {
            firstToAct = nextActiveIndex(players, firstToAct);
        }

        List<Card> fixedDeck = new ArrayList<>(parseCards(hand.getBoard()));
        usedCards.addAll(fixedDeck);
        // Pad remaining deck with unused cards in case street run-out needs cards
        for (Suit s : Suit.values()) {
            for (Rank r : Rank.values()) {
                Card c = new Card(r, s);
                if (!usedCards.contains(c)) {
                    fixedDeck.add(c);
                    usedCards.add(c);
                }
            }
        }

        return new GameState(GamePhase.PRE_FLOP, Collections.<Card>emptyList(), players, pot,
                Collections.<Action>emptyList(), dealerPos, firstToAct, currentBet,
                hand.getHandNumber(), 1, fixedDeck, 0, bb, bb);
    }

    private PlayerState postBlind(PlayerState p, int blind) {
        int actual = Math.min(blind, p.getChips());
        return p.commit(actual, actual);
    }

    private int nextActiveIndex(List<PlayerState> players, int fromIndex) {
        int n = players.size();
        for (int offset = 1; offset <= n; offset++) {
            int idx = (fromIndex + offset) % n;
            if (players.get(idx).canAct()) {
                return idx;
            }
        }
        return -1;
    }

    private List<Card> parseCards(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return Collections.emptyList();
        }
        List<Card> list = new ArrayList<>(codes.size());
        for (String code : codes) {
            Card c = parseCard(code);
            if (c != null) {
                list.add(c);
            }
        }
        return list;
    }

    private Card parseCard(String code) {
        if (code == null || code.length() < 2) return null;
        char suitCh = Character.toUpperCase(code.charAt(code.length() - 1));
        int rankVal;
        try {
            rankVal = Integer.parseInt(code.substring(0, code.length() - 1));
        } catch (NumberFormatException e) {
            return null;
        }
        Suit suit = null;
        if (suitCh == 'H') suit = Suit.HEARTS;
        else if (suitCh == 'D') suit = Suit.DIAMONDS;
        else if (suitCh == 'C') suit = Suit.CLUBS;
        else if (suitCh == 'S') suit = Suit.SPADES;
        if (suit == null) return null;

        for (Rank r : Rank.values()) {
            if (r.getValue() == rankVal) {
                return new Card(r, suit);
            }
        }
        return null;
    }

    private Action toCoreAction(ActionRecord ar) {
        if (ar == null) return null;
        return parseAction(ar.getSeatId(), ar.getActionType(), ar.getAmount());
    }

    public static Action parseAction(String playerId, String actionType, int amount) {
        if (playerId == null || actionType == null) return null;
        switch (actionType.toUpperCase(Locale.ROOT)) {
            case "FOLD": return new FoldAction(playerId);
            case "CHECK": return new CheckAction(playerId);
            case "CALL": return new CallAction(playerId);
            case "BET": return new BetAction(playerId, amount);
            case "RAISE": return new RaiseAction(playerId, amount);
            case "ALL_IN": return new AllInAction(playerId);
            default: return null;
        }
    }

    private PlayerState findPlayer(GameState state, String seatId) {
        for (PlayerState p : state.getPlayers()) {
            if (p.getSeatId().equals(seatId)) {
                return p;
            }
        }
        return null;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0d) / 100.0d;
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0d) / 10000.0d;
    }
}
