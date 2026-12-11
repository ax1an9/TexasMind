package com.texasholdem.server.replay;

import java.util.List;
import java.util.Optional;

public interface ReplayStore {
    void saveHand(String sessionId, HandRecord hand);
    void saveSession(GameSessionRecord session);
    List<GameSessionRecord> listSessions();
    Optional<GameSessionRecord> getSession(String sessionId);
    Optional<HandRecord> getHand(String sessionId, int handNumber);
    List<Integer> listHandNumbers(String sessionId);
}
