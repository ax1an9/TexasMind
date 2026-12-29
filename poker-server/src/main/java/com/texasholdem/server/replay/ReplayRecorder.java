package com.texasholdem.server.replay;

import com.texasholdem.ai.AgentDecision;
import com.texasholdem.core.eval.HandEvaluator;
import com.texasholdem.core.eval.HandValue;
import com.texasholdem.core.model.*;
import com.texasholdem.server.service.DecisionTelemetryMapper;
import com.texasholdem.server.session.PlayerConnection;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Component
public class ReplayRecorder {
    private static final HandEvaluator HAND_EVALUATOR = new HandEvaluator();

    private final Map<String, GameSessionRecord> sessions = new ConcurrentHashMap<>();
    private final ReplayStore replayStore;

    public ReplayRecorder(ReplayStore replayStore) {
        this.replayStore = replayStore;
    }

    public void onHandStarted(String sessionId, String roomId, int handNumber,
                              GameState state, Map<String, PlayerConnection> connections) {
        onHandStarted(sessionId, roomId, handNumber, state, connections, Collections.emptyMap(), 0, state.getBigBlind());
    }

    public void onHandStarted(String sessionId, String roomId, int handNumber,
                              GameState state, Map<String, PlayerConnection> connections,
                              Map<String, Integer> startingChips, int smallBlind, int bigBlind) {
        sessions.computeIfAbsent(sessionId, id -> {
            GameSessionRecord record = new GameSessionRecord();
            record.setSessionId(id);
            record.setRoomId(roomId);
            record.setStartTime(java.time.Instant.now().toString());
            List<PlayerRecord> players = new ArrayList<>();
            for (PlayerConnection conn : connections.values()) {
                PlayerRecord pr = new PlayerRecord();
                pr.setSeatId(conn.getSeatId());
                pr.setPlayerName(conn.getUserId());
                pr.setAiAgent(conn.isAiAgent());
                players.add(pr);
            }
            record.setPlayers(players);
            return record;
        });

        GameSessionRecord session = sessions.get(sessionId);
        synchronized (session) {
            // Merge any players who joined on later hands into the session roster
            Set<String> knownSeats = new HashSet<>();
            for (PlayerRecord existing : session.getPlayers()) {
                knownSeats.add(existing.getSeatId());
            }
            for (PlayerConnection conn : connections.values()) {
                if (!knownSeats.contains(conn.getSeatId())) {
                    PlayerRecord pr = new PlayerRecord();
                    pr.setSeatId(conn.getSeatId());
                    pr.setPlayerName(conn.getUserId());
                    pr.setAiAgent(conn.isAiAgent());
                    session.getPlayers().add(pr);
                    knownSeats.add(conn.getSeatId());
                }
            }
        }
        HandRecord hand = new HandRecord();
        hand.setHandNumber(handNumber);
        hand.setStartTime(java.time.Instant.now().toString());
        hand.setSmallBlind(smallBlind);
        hand.setBigBlind(bigBlind);
        hand.setStartingChips(new LinkedHashMap<>(startingChips));

        Map<String, List<String>> holeCards = new LinkedHashMap<>();
        for (PlayerState p : state.getPlayers()) {
            holeCards.put(p.getSeatId(), p.getHoleCards().stream()
                    .map(c -> c.getRank().getValue() + c.getSuit().name().substring(0, 1))
                    .collect(Collectors.toList()));
        }
        hand.setHoleCards(holeCards);

        hand.setDealerSeatId(state.getPlayers().get(state.getDealerPosition()).getSeatId());
        hand.setActions(new ArrayList<>());
        synchronized (session) {
            session.getHands().add(hand);
        }
    }

    public void onActionTaken(String sessionId, int handNumber, Action action, GamePhase fallbackPhase) {
        onActionTaken(sessionId, handNumber, action, fallbackPhase, null);
    }

    public void onActionTaken(String sessionId, int handNumber, Action action, GamePhase fallbackPhase,
                              AgentDecision aiMeta) {
        GameSessionRecord session = sessions.get(sessionId);
        if (session == null) return;

        synchronized (session) {
            HandRecord hand = findHand(session, handNumber);
            if (hand == null) return;

            GamePhase recordedPhase = action.getPhase() != null ? action.getPhase() : fallbackPhase;
            ActionRecord ar = new ActionRecord();
            ar.setSeatId(action.getPlayerId());
            ar.setActionType(action.getType().name());
            ar.setAmount(action.getAmount());
            ar.setPhase(recordedPhase.name());
            ar.setTimestampMs(System.currentTimeMillis());
            if (aiMeta != null) {
                DecisionTelemetryMapper.populateActionRecord(ar, aiMeta);
            }
            hand.getActions().add(ar);
        }
    }

    public void onHandCompleted(String sessionId, int handNumber, GameState state,
                                Map<String, Integer> finalChips, int totalPot) {
        GameSessionRecord session = sessions.get(sessionId);
        if (session == null) return;

        HandRecord hand;
        GameSessionRecord sessionSnapshot;
        synchronized (session) {
            hand = findHand(session, handNumber);
            if (hand == null) return;

            hand.setEndTime(java.time.Instant.now().toString());
            hand.setTotalPot(totalPot);
            hand.setFinalChips(new LinkedHashMap<>(finalChips));

            Map<String, Integer> chipChanges = new LinkedHashMap<>();
            Map<String, Integer> starting = hand.getStartingChips() != null
                    ? hand.getStartingChips() : Collections.emptyMap();
            String bestWinner = null;
            int bestGain = Integer.MIN_VALUE;
            for (Map.Entry<String, Integer> entry : finalChips.entrySet()) {
                int delta = entry.getValue() - starting.getOrDefault(entry.getKey(), entry.getValue());
                chipChanges.put(entry.getKey(), delta);
                if (delta > bestGain) {
                    bestGain = delta;
                    bestWinner = entry.getKey();
                }
            }
            hand.setChipChanges(chipChanges);
            hand.setWinnerSeatId(bestWinner);

            if (bestWinner != null && state.getBoard().size() >= 5) {
                for (PlayerState p : state.getPlayers()) {
                    if (p.getSeatId().equals(bestWinner) && !p.isFolded() && p.getHoleCards().size() == 2) {
                        List<Card> allCards = new ArrayList<>(state.getBoard());
                        allCards.addAll(p.getHoleCards());
                        try {
                            HandValue value = HAND_EVALUATOR.evaluateBest(allCards);
                            hand.setWinnerHandRank(value.getHandRank().name());
                        } catch (Exception ignored) {
                        }
                        break;
                    }
                }
            }

            hand.setBoard(state.getBoard().stream()
                    .map(c -> c.getRank().getValue() + c.getSuit().name().substring(0, 1))
                    .collect(Collectors.toList()));

            session.setFinalChips(new LinkedHashMap<>(finalChips));
            session.setEndTime(java.time.Instant.now().toString());
            // Remove persisted hand from in-memory list to avoid unbounded heap growth
            session.getHands().remove(hand);
            sessionSnapshot = snapshotSessionMetadata(session);
        }

        replayStore.saveHand(sessionId, hand);
        replayStore.saveSession(sessionSnapshot);
    }

    public void onSessionEnded(String sessionId) {
        if (sessionId != null) {
            GameSessionRecord removed = sessions.remove(sessionId);
            if (removed != null) {
                GameSessionRecord sessionSnapshot;
                synchronized (removed) {
                    sessionSnapshot = snapshotSessionMetadata(removed);
                }
                replayStore.saveSession(sessionSnapshot);
            }
        }
    }

    private GameSessionRecord snapshotSessionMetadata(GameSessionRecord session) {
        GameSessionRecord snapshot = new GameSessionRecord();
        snapshot.setSessionId(session.getSessionId());
        snapshot.setRoomId(session.getRoomId());
        snapshot.setStartTime(session.getStartTime());
        snapshot.setEndTime(session.getEndTime());
        snapshot.setPlayers(session.getPlayers() != null
                ? new ArrayList<>(session.getPlayers()) : Collections.emptyList());
        snapshot.setFinalChips(session.getFinalChips() != null
                ? new LinkedHashMap<>(session.getFinalChips()) : Collections.emptyMap());
        snapshot.setHands(Collections.emptyList());
        return snapshot;
    }

    private HandRecord findHand(GameSessionRecord session, int handNumber) {
        for (HandRecord h : session.getHands()) {
            if (h.getHandNumber() == handNumber) {
                return h;
            }
        }
        return null;
    }
}
