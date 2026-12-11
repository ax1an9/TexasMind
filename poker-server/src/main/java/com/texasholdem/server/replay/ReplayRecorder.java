package com.texasholdem.server.replay;

import com.texasholdem.core.model.*;
import com.texasholdem.server.session.PlayerConnection;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class ReplayRecorder {
    private final Map<String, GameSessionRecord> sessions = new ConcurrentHashMap<>();
    private final ReplayStore replayStore;

    public ReplayRecorder(ReplayStore replayStore) {
        this.replayStore = replayStore;
    }

    public void onHandStarted(String sessionId, String roomId, int handNumber,
                              GameState state, Map<String, PlayerConnection> connections) {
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
        HandRecord hand = new HandRecord();
        hand.setHandNumber(handNumber);
        hand.setStartTime(java.time.Instant.now().toString());

        Map<String, List<String>> holeCards = new HashMap<>();
        for (PlayerState p : state.getPlayers()) {
            holeCards.put(p.getSeatId(), p.getHoleCards().stream()
                    .map(c -> c.getRank().getValue() + c.getSuit().name().substring(0, 1))
                    .collect(java.util.stream.Collectors.toList()));
        }
        hand.setHoleCards(holeCards);

        hand.setDealerSeatId(state.getPlayers().get(state.getDealerPosition()).getSeatId());
        hand.setActions(new ArrayList<>());
        synchronized (session) {
            session.getHands().add(hand);
        }
    }

    public void onActionTaken(String sessionId, int handNumber, Action action, GamePhase fallbackPhase) {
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
            hand.getActions().add(ar);
        }
    }

    public void onHandCompleted(String sessionId, int handNumber, GameState state,
                                Map<String, Integer> finalChips, int totalPot) {
        GameSessionRecord session = sessions.get(sessionId);
        if (session == null) return;

        HandRecord hand;
        synchronized (session) {
            hand = findHand(session, handNumber);
            if (hand == null) return;

            hand.setEndTime(java.time.Instant.now().toString());
            hand.setTotalPot(totalPot);

            hand.setBoard(state.getBoard().stream()
                    .map(c -> c.getRank().getValue() + c.getSuit().name().substring(0, 1))
                    .collect(java.util.stream.Collectors.toList()));

            session.setFinalChips(finalChips);
            session.setEndTime(java.time.Instant.now().toString());
        }

        replayStore.saveHand(sessionId, hand);
    }

    public void onSessionEnded(String sessionId) {
        if (sessionId != null) {
            sessions.remove(sessionId);
        }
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
