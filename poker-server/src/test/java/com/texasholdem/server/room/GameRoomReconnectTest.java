package com.texasholdem.server.room;

import com.texasholdem.ai.AgentRegistry;
import com.texasholdem.ai.SimpleHoldemAgent;
import com.texasholdem.common.protocol.*;
import com.texasholdem.core.model.*;
import com.texasholdem.server.config.RoomTimeoutConfig;
import com.texasholdem.server.metrics.PokerMetrics;
import com.texasholdem.server.replay.FileReplayStore;
import com.texasholdem.server.replay.ReplayRecorder;
import com.texasholdem.server.service.BroadcastService;
import com.texasholdem.server.session.PlayerConnection;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class GameRoomReconnectTest {

    private record SentMessage(String userId, String destination, ServerMessage message) {}

    private static class RecordingBroadcastService extends BroadcastService {
        final List<SentMessage> userMessages = new CopyOnWriteArrayList<>();
        final List<ServerMessage> roomMessages = new CopyOnWriteArrayList<>();

        RecordingBroadcastService() {
            super(null);
        }

        @Override
        public void sendToUser(String userId, String destination, ServerMessage message) {
            userMessages.add(new SentMessage(userId, destination, message));
        }

        @Override
        public void sendToRoom(String roomId, ServerMessage message) {
            roomMessages.add(message);
        }

        @Override
        public void sendToLobby(ServerMessage message) {}

        <T extends ServerMessage> List<T> userMessagesOf(String userId, Class<T> type) {
            List<T> result = new ArrayList<>();
            for (SentMessage sm : userMessages) {
                if (userId.equals(sm.userId()) && type.isInstance(sm.message())) {
                    result.add(type.cast(sm.message()));
                }
            }
            return result;
        }

        <T extends ServerMessage> T lastRoomMessageOf(Class<T> type) {
            for (int i = roomMessages.size() - 1; i >= 0; i--) {
                if (type.isInstance(roomMessages.get(i))) {
                    return type.cast(roomMessages.get(i));
                }
            }
            return null;
        }
    }

    private static AgentRegistry defaultRegistry() {
        return new AgentRegistry(Collections.singletonMap("simple", new SimpleHoldemAgent()), "simple");
    }

    private static boolean waitUntil(long timeoutMs, java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(15);
        }
        return condition.getAsBoolean();
    }

    @Test
    void soloBotRoomSurvivesDisconnectAndClosesCleanlyOnGraceExpiry(@TempDir Path tempDir) throws Exception {
        ExecutorService aiExec = Executors.newSingleThreadExecutor();
        ExecutorService ioExec = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);
        RecordingBroadcastService broadcast = new RecordingBroadcastService();
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        PokerMetrics metrics = new PokerMetrics(meterRegistry);
        FileReplayStore store = new FileReplayStore(tempDir.toString());
        ReplayRecorder recorder = new ReplayRecorder(store);
        AtomicReference<String> closedRoom = new AtomicReference<>();
        AtomicReference<String> expiredUser = new AtomicReference<>();

        RoomTimeoutConfig timeouts = new RoomTimeoutConfig(220L, 5000L, 2000L);
        GameRoom room = new GameRoom(
                "room_solo", "Solo Room", new GameConfig(5, 10, 6, 200),
                broadcast, recorder, null, defaultRegistry(),
                aiExec, ioExec, scheduler, closedRoom::set, metrics, timeouts, expiredUser::set);
        try {
            assertTrue(room.join(new PlayerConnection("alice", "alice", false)));
            assertTrue(room.addBot("alice", "simple"));
            room.startNewHand("alice");
            room.awaitIdle();
            assertEquals(RoomStatus.PLAYING, room.getStatus());

            // Disconnect solo human: room and host MUST stay alive during grace period
            assertTrue(room.markDisconnected("alice"));
            assertEquals(RoomStatus.PLAYING, room.getStatus());
            assertEquals("alice", room.getHostId());
            assertFalse(room.isPlayerConnected("alice"));
            assertTrue(room.getPlayerIds().contains("alice"));
            assertEquals(1.0, meterRegistry.find("texasholdem.players.disconnected").counter().count());

            // After grace expires, room removes alice, closes, invokes callbacks, and flushes replay
            assertTrue(waitUntil(2000, () -> room.getStatus() == RoomStatus.CLOSED));
            assertEquals("room_solo", closedRoom.get());
            assertEquals("alice", expiredUser.get());
            assertEquals(1.0, meterRegistry.find("texasholdem.players.disconnect_expired").counter().count());

            // Reconnect after close returns false and sends ROOM_RESUME(false)
            assertFalse(room.reconnectPlayer("alice"));
            List<RoomResumeMessage> resumes = broadcast.userMessagesOf("alice", RoomResumeMessage.class);
            assertFalse(resumes.isEmpty());
            assertFalse(resumes.get(resumes.size() - 1).isResumed());

            ioExec.shutdown();
            assertTrue(ioExec.awaitTermination(5, TimeUnit.SECONDS));
            assertEquals(1, store.listSessions().size());
        } finally {
            room.close();
            aiExec.shutdownNow();
            ioExec.shutdownNow();
            scheduler.shutdownNow();
        }
    }

    @Test
    void disconnectTimeoutTransitions30sTo10sAndReconnectNeverExtendsTurnDeadline() throws Exception {
        ExecutorService aiExec = Executors.newSingleThreadExecutor();
        ExecutorService ioExec = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);
        RecordingBroadcastService broadcast = new RecordingBroadcastService();
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        PokerMetrics metrics = new PokerMetrics(meterRegistry);

        // Short deterministic timeouts: grace=5000ms, full=450ms, shortened=200ms
        RoomTimeoutConfig timeouts = new RoomTimeoutConfig(5000L, 450L, 200L);
        GameRoom room = new GameRoom(
                "room_turn", "Turn Room", new GameConfig(5, 10, 6, 200),
                broadcast, null, null, defaultRegistry(),
                aiExec, ioExec, scheduler, null, metrics, timeouts, null);
        try {
            assertTrue(room.join(new PlayerConnection("alice", "alice", false)));
            assertTrue(room.join(new PlayerConnection("bob", "bob", false)));
            room.setReady("bob", true);
            room.startNewHand("alice");
            room.awaitIdle();

            // Heads-up preflop: alice (dealer/SB) acts first, bob is BB.
            // Bob disconnects BEFORE his turn.
            assertTrue(room.markDisconnected("bob"));

            long beforeBobsFirstTurn = System.currentTimeMillis();
            room.applyAction("alice", new CallAction("alice"));
            room.awaitIdle();

            // Bob's FIRST disconnected turn keeps full humanTurnTimeoutMs (450ms)
            long firstDeadline = room.getCurrentTurnDeadlineEpochMs();
            long firstBudget = firstDeadline - beforeBobsFirstTurn;
            assertTrue(firstBudget >= 350L && firstBudget <= 650L,
                    "First disconnected turn should use full timeout (~450ms), got " + firstBudget);

            // Wait for Bob's 1st turn to time out -> safeFallbackAction (CHECK) advances to FLOP where Bob acts first
            assertTrue(waitUntil(1500, () -> {
                GameState snap = room.getCurrentGameStateSnapshot();
                return snap != null && snap.getPhase() == GamePhase.FLOP
                        && snap.getCurrentPlayer() != null
                        && "bob".equals(snap.getCurrentPlayer().getSeatId());
            }));

            // Bob's SECOND disconnected turn MUST be shortened to disconnectedTurnTimeoutMs (200ms)
            long secondDeadline = room.getCurrentTurnDeadlineEpochMs();
            long remainingAtStartOfSecond = secondDeadline - System.currentTimeMillis();
            assertTrue(remainingAtStartOfSecond > 0 && remainingAtStartOfSecond <= 250L,
                    "Second disconnected turn should be shortened (~200ms), got " + remainingAtStartOfSecond);

            // Wait 60ms, then Bob reconnects mid-turn
            Thread.sleep(60);
            assertTrue(room.reconnectPlayer("bob"));
            assertTrue(room.isPlayerConnected("bob"));
            assertEquals(1.0, meterRegistry.find("texasholdem.players.reconnected").counter().count());

            // STRICT Turn Time Budget Invariant: deadline MUST NOT be extended on reconnect
            assertEquals(secondDeadline, room.getCurrentTurnDeadlineEpochMs(),
                    "Reconnect MUST NOT extend current turn deadline");

            List<ActionRequiredMessage> bobActionReqs = broadcast.userMessagesOf("bob", ActionRequiredMessage.class);
            assertFalse(bobActionReqs.isEmpty());
            ActionRequiredMessage reconnectActionReq = bobActionReqs.get(bobActionReqs.size() - 1);
            assertTrue(reconnectActionReq.getTimeLimitMs() <= 160,
                    "Reconnect ActionRequiredMessage must carry true remaining time, got " + reconnectActionReq.getTimeLimitMs());

            // Bob acts manually in time -> Alice checks -> TURN -> Bob's NEXT turn restores full 450ms
            room.applyAction("bob", new CheckAction("bob"));
            room.applyAction("alice", new CheckAction("alice"));
            room.awaitIdle();

            GameState turnSnap = room.getCurrentGameStateSnapshot();
            assertEquals(GamePhase.TURN, turnSnap.getPhase());
            assertEquals("bob", turnSnap.getCurrentPlayer().getSeatId());

            List<ActionRequiredMessage> bobActionReqsAfter = broadcast.userMessagesOf("bob", ActionRequiredMessage.class);
            ActionRequiredMessage restoredReq = bobActionReqsAfter.get(bobActionReqsAfter.size() - 1);
            assertEquals(450, restoredReq.getTimeLimitMs(),
                    "Next turn after reconnect must restore full humanTurnTimeoutMs");
        } finally {
            room.close();
            aiExec.shutdownNow();
            ioExec.shutdownNow();
            scheduler.shutdownNow();
        }
    }

    @Test
    void onlineAfkTimeoutShortensNextTurnAndManualActionRestoresFullTimeout() throws Exception {
        ExecutorService aiExec = Executors.newSingleThreadExecutor();
        ExecutorService ioExec = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);
        RecordingBroadcastService broadcast = new RecordingBroadcastService();

        RoomTimeoutConfig timeouts = new RoomTimeoutConfig(5000L, 350L, 140L);
        GameRoom room = new GameRoom(
                "room_afk", "AFK Room", new GameConfig(5, 10, 6, 200),
                broadcast, null, null, defaultRegistry(),
                aiExec, ioExec, scheduler, null, PokerMetrics.noop(), timeouts, null);
        try {
            assertTrue(room.join(new PlayerConnection("alice", "alice", false)));
            assertTrue(room.join(new PlayerConnection("bob", "bob", false)));
            room.setReady("bob", true);
            room.startNewHand("alice");
            room.awaitIdle();

            // Alice calls -> Bob (online) gets full 350ms, goes AFK and times out -> auto-CHECK to FLOP
            room.applyAction("alice", new CallAction("alice"));
            room.awaitIdle();

            List<ActionRequiredMessage> reqsBefore = broadcast.userMessagesOf("bob", ActionRequiredMessage.class);
            assertEquals(350, reqsBefore.get(reqsBefore.size() - 1).getTimeLimitMs());

            assertTrue(waitUntil(1500, () -> {
                GameState snap = room.getCurrentGameStateSnapshot();
                return snap != null && snap.getPhase() == GamePhase.FLOP
                        && snap.getCurrentPlayer() != null
                        && "bob".equals(snap.getCurrentPlayer().getSeatId());
            }));

            // Subsequent turn while online MUST be shortened to 140ms
            List<ActionRequiredMessage> reqsShortened = broadcast.userMessagesOf("bob", ActionRequiredMessage.class);
            assertEquals(140, reqsShortened.get(reqsShortened.size() - 1).getTimeLimitMs());

            // Bob submits a valid manual action -> Alice checks -> TURN restores full 350ms
            room.applyAction("bob", new CheckAction("bob"));
            room.applyAction("alice", new CheckAction("alice"));
            room.awaitIdle();

            List<ActionRequiredMessage> reqsRestored = broadcast.userMessagesOf("bob", ActionRequiredMessage.class);
            assertEquals(350, reqsRestored.get(reqsRestored.size() - 1).getTimeLimitMs());
        } finally {
            room.close();
            aiExec.shutdownNow();
            ioExec.shutdownNow();
            scheduler.shutdownNow();
        }
    }

    @Test
    void invalidActionNeverExtendsTurnDeadline() throws Exception {
        ExecutorService aiExec = Executors.newSingleThreadExecutor();
        ExecutorService ioExec = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);
        RecordingBroadcastService broadcast = new RecordingBroadcastService();

        RoomTimeoutConfig timeouts = new RoomTimeoutConfig(5000L, 350L, 120L);
        GameRoom room = new GameRoom(
                "room_invalid", "Invalid Action Room", new GameConfig(5, 10, 6, 200),
                broadcast, null, null, defaultRegistry(),
                aiExec, ioExec, scheduler, null, PokerMetrics.noop(), timeouts, null);
        try {
            assertTrue(room.join(new PlayerConnection("alice", "alice", false)));
            assertTrue(room.join(new PlayerConnection("bob", "bob", false)));
            room.setReady("bob", true);
            room.startNewHand("alice");
            room.awaitIdle();

            long originalDeadline = room.getCurrentTurnDeadlineEpochMs();
            assertTrue(originalDeadline > System.currentTimeMillis());

            // Wait 120ms, then spam an illegal CHECK preflop (SB facing BB bet)
            Thread.sleep(120);
            room.applyAction("alice", new CheckAction("alice"));
            room.awaitIdle();

            // Must receive INVALID_ACTION error AND deadline must remain identical
            List<ErrorMessage> errors = broadcast.userMessagesOf("alice", ErrorMessage.class);
            assertTrue(errors.stream().anyMatch(e -> "INVALID_ACTION".equals(e.getErrorCode())));
            assertEquals(originalDeadline, room.getCurrentTurnDeadlineEpochMs(),
                    "INVALID_ACTION MUST NOT reset or extend currentTurnDeadlineEpochMs");

            // Original deadline fires within ~250ms (well under a fresh 350ms), auto-folding Alice
            assertTrue(waitUntil(450, () -> room.getStatus() == RoomStatus.WAITING),
                    "Turn must time out at original deadline without extension");
        } finally {
            room.close();
            aiExec.shutdownNow();
            ioExec.shutdownNow();
            scheduler.shutdownNow();
        }
    }

    @Test
    void hostHandoverAndDisconnectedSitOutAllowNextHandAndPrivacyOnMidHandReconnect() throws Exception {
        ExecutorService aiExec = Executors.newSingleThreadExecutor();
        ExecutorService ioExec = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);
        RecordingBroadcastService broadcast = new RecordingBroadcastService();

        RoomTimeoutConfig timeouts = new RoomTimeoutConfig(5000L, 5000L, 2000L);
        GameRoom room = new GameRoom(
                "room_sitout", "SitOut Room", new GameConfig(5, 10, 6, 200),
                broadcast, null, null, defaultRegistry(),
                aiExec, ioExec, scheduler, null, PokerMetrics.noop(), timeouts, null);
        try {
            assertTrue(room.join(new PlayerConnection("alice", "alice", false)));
            assertTrue(room.join(new PlayerConnection("bob", "bob", false)));
            assertTrue(room.join(new PlayerConnection("charlie", "charlie", false)));
            room.setReady("charlie", true);
            room.awaitIdle();
            assertEquals("alice", room.getHostId());

            // Host alice disconnects -> host MUST immediately hand over to bob (and bob becomes ready)
            assertTrue(room.markDisconnected("alice"));
            assertEquals("bob", room.getHostId());

            RoomStateMessage stateAfterDisconnect = broadcast.lastRoomMessageOf(RoomStateMessage.class);
            assertNotNull(stateAfterDisconnect);
            assertEquals("bob", stateAfterDisconnect.getHostId());
            assertTrue(stateAfterDisconnect.isCanStart(),
                    "Disconnected alice must NOT block remaining connected humans from starting");
            RoomStateMessage.PlayerSlot aliceSlot = stateAfterDisconnect.getPlayers().stream()
                    .filter(s -> "alice".equals(s.getSeatId())).findFirst().orElseThrow();
            assertFalse(aliceSlot.isConnected());

            // New host bob starts Hand #1 -> only bob & charlie are dealt cards (alice sits out)
            room.startNewHand("bob");
            room.awaitIdle();
            assertEquals(RoomStatus.PLAYING, room.getStatus());

            GameState hand1 = room.getCurrentGameStateSnapshot();
            assertEquals(2, hand1.getPlayers().size());
            assertTrue(hand1.getPlayers().stream().noneMatch(p -> "alice".equals(p.getSeatId())));

            // Alice reconnects mid-hand -> becomes normal player (not host) and gets spectator view with ALL hole cards hidden
            assertTrue(room.reconnectPlayer("alice"));
            assertEquals("bob", room.getHostId(), "Reconnected former host remains normal player");
            assertTrue(room.isPlayerConnected("alice"));

            List<RoomResumeMessage> aliceResumes = broadcast.userMessagesOf("alice", RoomResumeMessage.class);
            assertFalse(aliceResumes.isEmpty());
            assertTrue(aliceResumes.get(aliceResumes.size() - 1).isResumed());

            List<GameStateMessage> aliceStates = broadcast.userMessagesOf("alice", GameStateMessage.class);
            assertFalse(aliceStates.isEmpty());
            GameStateMessage spectatorView = aliceStates.get(aliceStates.size() - 1);
            assertEquals(2, spectatorView.getPlayers().size());
            for (PlayerView pv : spectatorView.getPlayers()) {
                assertNull(pv.getHoleCards(), "Mid-hand reconnected spectator MUST NOT see any player's hole cards");
            }

            // Settle Hand #1 by current actor folding
            String firstActor = hand1.getCurrentPlayer().getSeatId();
            room.applyAction(firstActor, new FoldAction(firstActor));
            room.awaitIdle();
            assertEquals(RoomStatus.WAITING, room.getStatus());

            // Hand #2 automatically deals reconnected alice back in (all 3 players!)
            room.startNewHand("bob");
            room.awaitIdle();
            GameState hand2 = room.getCurrentGameStateSnapshot();
            assertEquals(3, hand2.getPlayers().size());
            assertTrue(hand2.getPlayers().stream().anyMatch(p -> "alice".equals(p.getSeatId())));
        } finally {
            room.close();
            aiExec.shutdownNow();
            ioExec.shutdownNow();
            scheduler.shutdownNow();
        }
    }

    @Test
    void explicitLeaveCancelsGraceTimerAndRemovesPlayerImmediately() throws Exception {
        ExecutorService aiExec = Executors.newSingleThreadExecutor();
        ExecutorService ioExec = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);
        RecordingBroadcastService broadcast = new RecordingBroadcastService();
        AtomicReference<String> expiredUser = new AtomicReference<>();

        RoomTimeoutConfig timeouts = new RoomTimeoutConfig(180L, 5000L, 2000L);
        GameRoom room = new GameRoom(
                "room_leave", "Leave Room", new GameConfig(5, 10, 6, 200),
                broadcast, null, null, defaultRegistry(),
                aiExec, ioExec, scheduler, null, PokerMetrics.noop(), timeouts, expiredUser::set);
        try {
            assertTrue(room.join(new PlayerConnection("alice", "alice", false)));
            assertTrue(room.join(new PlayerConnection("bob", "bob", false)));

            assertTrue(room.markDisconnected("alice"));
            // Explicit leave immediately removes alice and cancels grace expiry callback
            assertTrue(room.removePlayer("alice"));
            assertFalse(room.getPlayerIds().contains("alice"));
            assertEquals("bob", room.getHostId());

            Thread.sleep(260);
            assertNull(expiredUser.get(), "Cancelled grace timer must not fire onPlayerExpired after explicit leave");
        } finally {
            room.close();
            aiExec.shutdownNow();
            ioExec.shutdownNow();
            scheduler.shutdownNow();
        }
    }
}
