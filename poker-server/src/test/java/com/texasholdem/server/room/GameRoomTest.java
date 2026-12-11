package com.texasholdem.server.room;

import com.texasholdem.ai.HintResult;
import com.texasholdem.ai.SimpleHoldemAgent;
import com.texasholdem.common.protocol.ServerMessage;
import com.texasholdem.core.model.GameConfig;
import com.texasholdem.server.service.BroadcastService;
import com.texasholdem.server.session.PlayerConnection;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class GameRoomTest {

    private static class NoOpBroadcastService extends BroadcastService {
        NoOpBroadcastService() {
            super(null);
        }

        @Override
        public void sendToUser(String userId, String destination, ServerMessage message) {}

        @Override
        public void sendToRoom(String roomId, ServerMessage message) {}

        @Override
        public void sendToLobby(ServerMessage message) {}
    }

    @Test
    void leavingMidHandFoldsCurrentActorAndClosesWhenNoHumansRemain() {
        ExecutorService aiExec = Executors.newSingleThreadExecutor();
        ExecutorService ioExec = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        AtomicReference<String> closedRoomId = new AtomicReference<>();

        try {
            GameConfig cfg = new GameConfig(5, 10, 6, 200);
            GameRoom room = new GameRoom(
                    "room_1", "Test Room", cfg,
                    new NoOpBroadcastService(), null, null,
                    new SimpleHoldemAgent(), null,
                    aiExec, ioExec, scheduler,
                    closedRoomId::set);

            assertTrue(room.join(new PlayerConnection("alice", "alice", false)));
            assertTrue(room.join(new PlayerConnection("bob", "bob", false)));
            room.setReady("bob", true);

            room.startNewHand("alice");
            assertEquals(RoomStatus.PLAYING, room.getStatus());

            // Hint works without error
            HintResult hint = room.getHint("alice");
            assertNotNull(hint);
            assertNotNull(hint.getSuggestedAction());

            // In heads-up, dealer (alice) acts first preflop; leaving should fold her and settle hand
            assertTrue(room.removePlayer("alice"));
            assertEquals(RoomStatus.WAITING, room.getStatus());
            assertEquals("bob", room.getHostId());

            // Removing the last human player closes the room and triggers cleanup callback
            assertTrue(room.removePlayer("bob"));
            assertEquals(RoomStatus.CLOSED, room.getStatus());
            assertEquals("room_1", closedRoomId.get());
        } finally {
            aiExec.shutdownNow();
            ioExec.shutdownNow();
            scheduler.shutdownNow();
        }
    }
}
