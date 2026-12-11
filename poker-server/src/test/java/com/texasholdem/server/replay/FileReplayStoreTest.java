package com.texasholdem.server.replay;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class FileReplayStoreTest {

    @Test
    void savesAndReadsSessionAndHandsInOrder(@TempDir Path tempDir) {
        FileReplayStore store = new FileReplayStore(tempDir.toString());

        GameSessionRecord s1 = new GameSessionRecord();
        s1.setSessionId("room_1_1000");
        s1.setRoomId("room_1");
        s1.setStartTime("2026-12-11T10:00:00Z");
        store.saveSession(s1);

        HandRecord h1 = new HandRecord();
        h1.setHandNumber(1);
        h1.setDealerSeatId("alice");
        h1.setTotalPot(80);
        h1.setWinnerSeatId("alice");
        h1.setBoard(Arrays.asList("14H", "13H", "12H", "2C", "7D"));
        store.saveHand("room_1_1000", h1);

        HandRecord h2 = new HandRecord();
        h2.setHandNumber(2);
        h2.setTotalPot(40);
        store.saveHand("room_1_1000", h2);

        assertEquals(1, store.listSessions().size());
        assertEquals(Arrays.asList(1, 2), store.listHandNumbers("room_1_1000"));

        Optional<HandRecord> loaded = store.getHand("room_1_1000", 1);
        assertTrue(loaded.isPresent());
        assertEquals("alice", loaded.get().getWinnerSeatId());
        assertEquals(80, loaded.get().getTotalPot());
        assertEquals(5, loaded.get().getBoard().size());
    }

    @Test
    void rejectsPathTraversalSessionIds(@TempDir Path tempDir) {
        FileReplayStore store = new FileReplayStore(tempDir.toString());
        assertFalse(store.getSession("../etc").isPresent());
        assertFalse(store.getHand("../../secret", 1).isPresent());
        assertTrue(store.listHandNumbers("../bad").isEmpty());
    }
}
