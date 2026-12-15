package com.texasholdem.server.room;

import com.texasholdem.ai.BuiltinAgent;
import com.texasholdem.ai.HintResult;
import com.texasholdem.ai.SimpleHoldemAgent;
import com.texasholdem.common.protocol.ServerMessage;
import com.texasholdem.core.model.BetAction;
import com.texasholdem.core.model.CallAction;
import com.texasholdem.core.model.GameConfig;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;
import com.texasholdem.server.replay.FileReplayStore;
import com.texasholdem.server.replay.ReplayRecorder;
import com.texasholdem.server.service.BroadcastService;
import com.texasholdem.server.session.PlayerConnection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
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
            room.awaitIdle();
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

    @Test
    void aiExceptionAndIllegalActionFallBackWithoutStalling() throws Exception {
        ExecutorService aiExec = Executors.newSingleThreadExecutor();
        ExecutorService ioExec = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

        BuiltinAgent throwingAgent = (state, self) -> {
            throw new RuntimeException("Simulated agent crash");
        };
        BuiltinAgent illegalAgent = (state, self) -> new BetAction(self.getSeatId(), 50);

        try {
            for (BuiltinAgent faulty : new BuiltinAgent[]{throwingAgent, illegalAgent}) {
                GameConfig cfg = new GameConfig(5, 10, 6, 200);
                GameRoom room = new GameRoom(
                        "room_fault", "Fault Room", cfg,
                        new NoOpBroadcastService(), null, null,
                        faulty, null,
                        aiExec, ioExec, scheduler, null);
                try {
                    assertTrue(room.join(new PlayerConnection("alice", "alice", false)));
                    assertTrue(room.addBot("alice", "simple"));
                    room.startNewHand("alice");
                    room.awaitIdle();
                    assertEquals(RoomStatus.PLAYING, room.getStatus());
                    // Alice (dealer/SB) calls preflop so BB (Bot_1) must act
                    room.applyAction("alice", new CallAction("alice"));

                    long deadline = System.currentTimeMillis() + 3000;
                    while (room.getStatus() == RoomStatus.PLAYING && System.currentTimeMillis() < deadline) {
                        Thread.sleep(50);
                        // If bot checked and flop started, fold alice to settle
                        room.applyAction("alice", new com.texasholdem.core.model.FoldAction("alice"));
                    }
                    assertEquals(RoomStatus.WAITING, room.getStatus(), "Faulty AI must fall back instead of stalling");
                } finally {
                    room.close();
                }
            }
        } finally {
            aiExec.shutdownNow();
            ioExec.shutdownNow();
            scheduler.shutdownNow();
        }
    }

    @Test
    void closingRoomImmediatelyAfterSettlementStillPersistsFinalHandReplay(@TempDir Path tempDir) throws Exception {
        ExecutorService aiExec = Executors.newSingleThreadExecutor();
        ExecutorService ioExec = Executors.newFixedThreadPool(2);
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

        FileReplayStore store = new FileReplayStore(tempDir.toString());
        ReplayRecorder recorder = new ReplayRecorder(store);

        try {
            GameConfig cfg = new GameConfig(5, 10, 6, 200);
            GameRoom room = new GameRoom(
                    "room_replay", "Replay Room", cfg,
                    new NoOpBroadcastService(), recorder, null,
                    new SimpleHoldemAgent(), null,
                    aiExec, ioExec, scheduler, null);

            assertTrue(room.join(new PlayerConnection("alice", "alice", false)));
            assertTrue(room.addBot("alice", "simple"));
            room.startNewHand("alice");

            // Alice leaves mid-hand -> folds -> settles hand (queues onHandCompleted) -> closes room (queues onSessionEnded)
            assertTrue(room.removePlayer("alice"));
            assertEquals(RoomStatus.CLOSED, room.getStatus());

            ioExec.shutdown();
            assertTrue(ioExec.awaitTermination(5, TimeUnit.SECONDS));

            assertEquals(1, store.listSessions().size());
            String sid = store.listSessions().get(0).getSessionId();
            assertEquals(1, store.listHandNumbers(sid).size(), "Final hand replay must not be lost on immediate room close");
        } finally {
            aiExec.shutdownNow();
            ioExec.shutdownNow();
            scheduler.shutdownNow();
        }
    }
}
