package com.texasholdem.server.room;

import com.texasholdem.ai.AgentRegistry;
import com.texasholdem.ai.BuiltinAgent;
import com.texasholdem.ai.HintResult;
import com.texasholdem.ai.SimpleHoldemAgent;
import com.texasholdem.ai.algo.MonteCarloAgent;
import com.texasholdem.common.protocol.ActionRequiredMessage;
import com.texasholdem.common.protocol.GameResultMessage;
import com.texasholdem.common.protocol.ServerMessage;
import com.texasholdem.core.model.BetAction;
import com.texasholdem.core.model.CallAction;
import com.texasholdem.core.model.CheckAction;
import com.texasholdem.core.model.FoldAction;
import com.texasholdem.core.model.GameConfig;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;
import com.texasholdem.server.replay.ActionRecord;
import com.texasholdem.server.replay.FileReplayStore;
import com.texasholdem.server.replay.HandRecord;
import com.texasholdem.server.replay.ReplayRecorder;
import com.texasholdem.server.service.BroadcastService;
import com.texasholdem.server.session.PlayerConnection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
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

    @Test
    void inGameResultOmitsAiDecisionsWhileReplayPreservesFullTelemetry(@TempDir Path tempDir) throws Exception {
        ExecutorService aiExec = Executors.newSingleThreadExecutor();
        ExecutorService ioExec = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        AtomicReference<GameResultMessage> capturedResult = new AtomicReference<>();
        AtomicReference<GameResultMessage> capturedReconnectResult = new AtomicReference<>();
        AtomicReference<ActionRequiredMessage> pendingAliceTurn = new AtomicReference<>();

        BroadcastService capturingBroadcast = new NoOpBroadcastService() {
            @Override
            public void sendToUser(String userId, String destination, ServerMessage message) {
                if ("alice".equals(userId) && message instanceof ActionRequiredMessage arm) {
                    pendingAliceTurn.set(arm);
                } else if ("alice".equals(userId) && "/queue/game-result".equals(destination)
                        && message instanceof GameResultMessage grm) {
                    capturedReconnectResult.set(grm);
                }
            }

            @Override
            public void sendToRoom(String roomId, ServerMessage message) {
                if (message instanceof GameResultMessage grm) {
                    capturedResult.set(grm);
                }
            }
        };

        FileReplayStore store = new FileReplayStore(tempDir.toString());
        ReplayRecorder recorder = new ReplayRecorder(store);
        Map<String, BuiltinAgent> agents = new LinkedHashMap<>();
        agents.put(SimpleHoldemAgent.AGENT_TYPE, new SimpleHoldemAgent());
        agents.put(MonteCarloAgent.AGENT_TYPE, new MonteCarloAgent(50, 0.45d, new Random(42L)));
        AgentRegistry registry = new AgentRegistry(agents, SimpleHoldemAgent.AGENT_TYPE);

        try {
            GameConfig cfg = new GameConfig(5, 10, 6, 200);
            GameRoom room = new GameRoom(
                    "room_no_spoiler", "No Spoiler Room", cfg,
                    capturingBroadcast, recorder, null,
                    registry, aiExec, ioExec, scheduler, null);

            try {
                assertTrue(room.join(new PlayerConnection("alice", "alice", false)));
                assertTrue(room.addBot("alice", MonteCarloAgent.AGENT_TYPE));
                room.startNewHand("alice");

                // Let the bot take at least one action by calling/checking on Alice's first turn, then folding to settle
                int aliceTurns = 0;
                long deadline = System.currentTimeMillis() + 5000L;
                while (capturedResult.get() == null && System.currentTimeMillis() < deadline) {
                    ActionRequiredMessage turn = pendingAliceTurn.getAndSet(null);
                    if (turn != null) {
                        aliceTurns++;
                        if (aliceTurns == 1) {
                            boolean canCall = turn.getValidActions() != null && turn.getValidActions().contains("CALL");
                            room.applyAction("alice", canCall ? new CallAction("alice") : new CheckAction("alice"));
                        } else {
                            room.applyAction("alice", new FoldAction("alice"));
                        }
                    }
                    Thread.sleep(20);
                }
                assertTrue(room.getStatus() == RoomStatus.WAITING || room.getStatus() == RoomStatus.GAME_OVER,
                        "Hand should settle promptly");

                GameResultMessage result = capturedResult.get();
                assertNotNull(result, "GameResultMessage should be broadcast on settlement");
                assertTrue(result.getAiDecisions() == null || result.getAiDecisions().isEmpty(),
                        "In-game GameResultMessage must not expose AI decision telemetry");

                // Reconnecting after settlement must also not leak AI telemetry via unicast /queue/game-result
                assertTrue(room.reconnectPlayer("alice"));
                GameResultMessage reconnectResult = capturedReconnectResult.get();
                assertNotNull(reconnectResult, "Reconnect should resend settled GameResultMessage");
                assertTrue(reconnectResult.getAiDecisions() == null || reconnectResult.getAiDecisions().isEmpty(),
                        "Reconnect GameResultMessage must not expose AI decision telemetry");
            } finally {
                room.close();
            }

            ioExec.shutdown();
            assertTrue(ioExec.awaitTermination(5, TimeUnit.SECONDS));

            assertEquals(1, store.listSessions().size());
            String sid = store.listSessions().get(0).getSessionId();
            HandRecord hand = store.getHand(sid, 1).orElseThrow();
            ActionRecord aiAction = hand.getActions().stream()
                    .filter(a -> !"alice".equals(a.getSeatId()))
                    .findFirst()
                    .orElse(null);
            assertNotNull(aiAction, "Bot should have taken at least one action recorded in replay");
            assertEquals("Bot_1", aiAction.getSeatId());
            assertEquals(MonteCarloAgent.AGENT_TYPE, aiAction.getAgentType());
            assertNotNull(aiAction.getSummary(), "Replay should preserve AI summary");
            assertNotNull(aiAction.getMetrics(), "Replay should preserve AI metrics");
            assertNotNull(aiAction.getCandidates(), "Replay should preserve AI candidate distribution");
            assertFalse(aiAction.getCandidates().isEmpty());
            assertNotNull(aiAction.getDetails(), "Replay should preserve AI details");
            assertNotNull(aiAction.getDetails().get("intent"), "Replay should preserve strategic intent");
        } finally {
            aiExec.shutdownNow();
            ioExec.shutdownNow();
            scheduler.shutdownNow();
        }
    }
}
