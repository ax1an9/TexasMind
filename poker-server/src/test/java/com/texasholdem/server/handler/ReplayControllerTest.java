package com.texasholdem.server.handler;

import com.texasholdem.server.replay.FileReplayStore;
import com.texasholdem.server.replay.GameSessionRecord;
import com.texasholdem.server.replay.HandRecord;
import com.texasholdem.server.replay.PlayerRecord;
import com.texasholdem.server.session.AuthService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ReplayControllerTest {

    @TempDir
    Path tempDir;

    private PlayerRecord human(String id) {
        PlayerRecord p = new PlayerRecord();
        p.setSeatId(id);
        p.setPlayerName(id);
        p.setAiAgent(false);
        return p;
    }

    private PlayerRecord bot(String id) {
        PlayerRecord p = new PlayerRecord();
        p.setSeatId(id);
        p.setPlayerName(id);
        p.setAiAgent(true);
        return p;
    }

    @Test
    @SuppressWarnings("unchecked")
    void usersCanOnlyListAndReadSessionsTheyParticipatedIn() {
        FileReplayStore store = new FileReplayStore(tempDir.toString());
        AuthService auth = new AuthService();
        ReplayController controller = new ReplayController(store, auth);

        String aliceToken = "Bearer " + auth.login("alice", null).getToken();
        String bobToken = "Bearer " + auth.login("bob", null).getToken();

        GameSessionRecord aliceSession = new GameSessionRecord();
        aliceSession.setSessionId("room_1_100");
        aliceSession.setRoomId("room_1");
        aliceSession.setPlayers(Arrays.asList(human("alice"), bot("Bot_1")));
        store.saveSession(aliceSession);

        HandRecord aliceHand = new HandRecord();
        aliceHand.setHandNumber(1);
        java.util.Map<String, Integer> chips = new java.util.LinkedHashMap<>();
        chips.put("alice", 1000);
        chips.put("Bot_1", 1000);
        aliceHand.setStartingChips(chips);
        store.saveHand("room_1_100", aliceHand);

        // Alice sees her own session
        ResponseEntity<?> aliceList = controller.listSessions(aliceToken);
        assertEquals(HttpStatus.OK, aliceList.getStatusCode());
        List<?> aliceSessions = (List<?>) ((Map<String, Object>) aliceList.getBody()).get("sessions");
        assertEquals(1, aliceSessions.size());

        // Bob must NOT see Alice's session in list
        ResponseEntity<?> bobList = controller.listSessions(bobToken);
        assertEquals(HttpStatus.OK, bobList.getStatusCode());
        List<?> bobSessions = (List<?>) ((Map<String, Object>) bobList.getBody()).get("sessions");
        assertTrue(bobSessions.isEmpty());

        // Bob gets 403 on direct session or hand IDOR access
        assertEquals(HttpStatus.FORBIDDEN, controller.getSession("room_1_100", bobToken).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, controller.getHand("room_1_100", 1, bobToken).getStatusCode());

        // Alice gets 200 on her own session and hand
        assertEquals(HttpStatus.OK, controller.getSession("room_1_100", aliceToken).getStatusCode());
        assertEquals(HttpStatus.OK, controller.getHand("room_1_100", 1, aliceToken).getStatusCode());
    }

    @Test
    void malformedHandWithoutParticipantMetadataFailsClosed() {
        FileReplayStore store = new FileReplayStore(tempDir.toString());
        AuthService auth = new AuthService();
        ReplayController controller = new ReplayController(store, auth);

        String aliceToken = "Bearer " + auth.login("alice", null).getToken();

        GameSessionRecord session = new GameSessionRecord();
        session.setSessionId("room_2_200");
        session.setRoomId("room_2");
        session.setPlayers(Arrays.asList(human("alice"), bot("Bot_1")));
        store.saveSession(session);

        HandRecord malformedHand = new HandRecord();
        malformedHand.setHandNumber(1);
        store.saveHand("room_2_200", malformedHand);

        assertEquals(HttpStatus.FORBIDDEN, controller.getHand("room_2_200", 1, aliceToken).getStatusCode());
    }
}
