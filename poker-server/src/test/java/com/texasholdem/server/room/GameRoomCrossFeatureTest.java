package com.texasholdem.server.room;

import com.texasholdem.ai.AgentRegistry;
import com.texasholdem.ai.SimpleHoldemAgent;
import com.texasholdem.common.protocol.*;
import com.texasholdem.core.model.*;
import com.texasholdem.server.config.RoomTimeoutConfig;
import com.texasholdem.server.metrics.PokerMetrics;
import com.texasholdem.server.service.BroadcastService;
import com.texasholdem.server.session.PlayerConnection;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Cross-feature integration tests verifying the joint invariants between:
 * - Requirement 1: Disconnect grace period, sit-out, and mid-hand reconnection
 * - Requirement 2: Decoupled Tournament mode, zero-sum ledger with departures, and dealer rotation
 */
class GameRoomCrossFeatureTest {

    private static class CapturingBroadcastService extends BroadcastService {
        final List<ServerMessage> roomMessages = new CopyOnWriteArrayList<>();
        final Map<String, List<ServerMessage>> userMessages = new ConcurrentHashMap<>();

        CapturingBroadcastService() {
            super(null);
        }

        @Override
        public void sendToUser(String userId, String destination, ServerMessage message) {
            userMessages.computeIfAbsent(userId, k -> new CopyOnWriteArrayList<>()).add(message);
        }

        @Override
        public void sendToRoom(String roomId, ServerMessage message) {
            roomMessages.add(message);
        }

        @Override
        public void sendToLobby(ServerMessage message) {}

        SessionSummaryMessage latestSessionSummary() {
            for (int i = roomMessages.size() - 1; i >= 0; i--) {
                if (roomMessages.get(i) instanceof SessionSummaryMessage summary) {
                    return summary;
                }
            }
            return null;
        }

        <T extends ServerMessage> T latestUserMessage(String userId, Class<T> type) {
            List<ServerMessage> list = userMessages.getOrDefault(userId, Collections.emptyList());
            for (int i = list.size() - 1; i >= 0; i--) {
                if (type.isInstance(list.get(i))) {
                    return type.cast(list.get(i));
                }
            }
            return null;
        }
    }

    private AgentRegistry simpleRegistry() {
        return new AgentRegistry(Collections.singletonMap("simple", new SimpleHoldemAgent()), "simple");
    }

    private void playAllInBetween(GameRoom room, Set<String> contenders) {
        int guard = 0;
        while (room.getStatus() == RoomStatus.PLAYING && guard++ < 60) {
            GameState state = room.getCurrentGameStateSnapshot();
            if (state == null || state.getPhase() == GamePhase.SETTLED) {
                break;
            }
            PlayerState current = state.getCurrentPlayer();
            if (current == null) {
                break;
            }
            String seatId = current.getSeatId();
            if (!contenders.contains(seatId)) {
                room.applyAction(seatId, new FoldAction(seatId));
            } else {
                int toCall = Math.max(0, state.getCurrentBet() - current.getRoundContribution());
                if (toCall >= current.getChips() || current.canReopenRaise()) {
                    room.applyAction(seatId, new AllInAction(seatId));
                } else {
                    room.applyAction(seatId, new CallAction(seatId));
                }
            }
            room.awaitIdle();
        }
    }

    private void foldUntilSettled(GameRoom room) {
        int guard = 0;
        while (room.getStatus() == RoomStatus.PLAYING && guard++ < 30) {
            GameState state = room.getCurrentGameStateSnapshot();
            if (state == null || state.getPhase() == GamePhase.SETTLED) {
                break;
            }
            PlayerState current = state.getCurrentPlayer();
            if (current == null) {
                break;
            }
            room.applyAction(current.getSeatId(), new FoldAction(current.getSeatId()));
            room.awaitIdle();
        }
    }

    @Test
    void disconnectGraceExpiryInTournamentPreservesZeroSumLedgerAndFinishesChampion() throws Exception {
        ExecutorService aiExec = Executors.newSingleThreadExecutor();
        ExecutorService ioExec = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        CapturingBroadcastService broadcast = new CapturingBroadcastService();
        CountDownLatch expiredLatch = new CountDownLatch(1);
        List<String> expiredUsers = new CopyOnWriteArrayList<>();

        try {
            GameConfig cfg = new GameConfig(5, 10, 6, 100);
            RoomTimeoutConfig timeouts = new RoomTimeoutConfig(150L, 3000L, 1000L);
            GameRoom room = new GameRoom(
                    "room_cf1", "Cross Feature Tournament", cfg,
                    RoomModePolicyFactory.create(RoomMode.TOURNAMENT),
                    broadcast, null, null, simpleRegistry(),
                    aiExec, ioExec, scheduler, null, PokerMetrics.noop(),
                    timeouts,
                    expiredId -> {
                        expiredUsers.add(expiredId);
                        expiredLatch.countDown();
                    });
            try {
                assertTrue(room.join(new PlayerConnection("alice", "alice", false)));
                assertTrue(room.join(new PlayerConnection("bob", "bob", false)));
                assertTrue(room.join(new PlayerConnection("charlie", "charlie", false)));
                room.setReady("bob", true);
                room.setReady("charlie", true);
                room.awaitIdle();

                // Hand 1: quick fold so session is active and chips shift from blinds
                room.startNewHand("alice");
                room.awaitIdle();
                foldUntilSettled(room);
                assertEquals(RoomStatus.WAITING, room.getStatus());

                int bobChipsBeforeDisconnect = room.getPlayerChips("bob");
                assertTrue(bobChipsBeforeDisconnect > 0);

                // Bob disconnects and lets the 150ms grace period expire
                assertTrue(room.markDisconnected("bob"));
                assertTrue(expiredLatch.await(3, TimeUnit.SECONDS), "Bob should expire after grace period");
                room.awaitIdle();

                assertEquals(List.of("bob"), expiredUsers);
                assertFalse(room.getPlayerIds().contains("bob"));
                assertEquals(RoomStatus.WAITING, room.getStatus());

                // Remaining 2 players (alice & charlie) play until one is eliminated
                int handsGuard = 0;
                while (room.getStatus() != RoomStatus.GAME_OVER && handsGuard++ < 15) {
                    room.startNewHand("alice");
                    room.awaitIdle();
                    playAllInBetween(room, Set.of("alice", "charlie"));
                }

                assertEquals(RoomStatus.GAME_OVER, room.getStatus());
                SessionSummaryMessage summary = broadcast.latestSessionSummary();
                assertNotNull(summary, "Expected SessionSummaryMessage when tournament finishes");
                assertEquals(3, summary.getPlayers().size(), "Expired player must remain in session ledger");

                SessionSummaryMessage.PlayerSummary bobSummary = summary.getPlayers().stream()
                        .filter(p -> "bob".equals(p.getSeatId()))
                        .findFirst()
                        .orElse(null);
                assertNotNull(bobSummary);
                assertTrue(bobSummary.isDeparted(), "Expired player must be flagged departed");
                assertEquals(bobChipsBeforeDisconnect, bobSummary.getFinalChips());

                int totalNet = summary.getPlayers().stream()
                        .mapToInt(SessionSummaryMessage.PlayerSummary::getNetChange)
                        .sum();
                assertEquals(0, totalNet, "Global zero-sum invariant must hold with grace-expired departure");
            } finally {
                room.close();
            }
        } finally {
            aiExec.shutdownNow();
            ioExec.shutdownNow();
            scheduler.shutdownNow();
        }
    }

    @Test
    void unifiedSitOutSkipsEliminatedAndDisconnectedSeatsAndProtectsSpectatorHoleCards() {
        ExecutorService aiExec = Executors.newSingleThreadExecutor();
        ExecutorService ioExec = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        CapturingBroadcastService broadcast = new CapturingBroadcastService();

        try {
            GameConfig cfg = new GameConfig(5, 10, 6, 100);
            RoomTimeoutConfig timeouts = new RoomTimeoutConfig(10_000L, 5000L, 2000L);
            GameRoom room = new GameRoom(
                    "room_cf2", "Unified SitOut Table", cfg,
                    RoomModePolicyFactory.create(RoomMode.TOURNAMENT),
                    broadcast, null, null, simpleRegistry(),
                    aiExec, ioExec, scheduler, null, PokerMetrics.noop(),
                    timeouts, null);
            try {
                assertTrue(room.join(new PlayerConnection("p1", "p1", false)));
                assertTrue(room.join(new PlayerConnection("p2", "p2", false)));
                assertTrue(room.join(new PlayerConnection("p3", "p3", false)));
                assertTrue(room.join(new PlayerConnection("p4", "p4", false)));
                room.setReady("p2", true);
                room.setReady("p3", true);
                room.setReady("p4", true);
                room.awaitIdle();

                // Bust either p2 or p3 in all-in confrontation (loop in case of rare split pot)
                int guard = 0;
                while (!room.isPlayerEliminated("p2") && !room.isPlayerEliminated("p3") && guard++ < 10) {
                    room.startNewHand("p1");
                    room.awaitIdle();
                    playAllInBetween(room, Set.of("p2", "p3"));
                }

                String eliminatedId = room.isPlayerEliminated("p2") ? "p2" : "p3";
                String disconnectedId = eliminatedId.equals("p2") ? "p3" : "p2";
                assertTrue(room.isPlayerEliminated(eliminatedId));
                assertFalse(room.isPlayerEliminated(disconnectedId));
                assertEquals(RoomStatus.WAITING, room.getStatus());

                // Disconnect the surviving middle seat so BOTH p2 and p3 are sitting out
                assertTrue(room.markDisconnected(disconnectedId));
                room.awaitIdle();

                RoomStateMessage waitingState = broadcast.latestUserMessage("p1", RoomStateMessage.class);
                if (waitingState == null) {
                    for (int i = broadcast.roomMessages.size() - 1; i >= 0; i--) {
                        if (broadcast.roomMessages.get(i) instanceof RoomStateMessage rsm) {
                            waitingState = rsm;
                            break;
                        }
                    }
                }
                assertNotNull(waitingState);
                assertTrue(waitingState.isCanStart(), "Disconnected + eliminated middle seats must not block start");

                // Verify expected clockwise dealer among active seats [p1, p4]
                String previousDealer = room.getLastDealerSeatId();
                String expectedNextDealer = "p1".equals(previousDealer) || "p2".equals(previousDealer) || "p3".equals(previousDealer)
                        ? "p4"
                        : "p1";

                room.startNewHand("p1");
                room.awaitIdle();
                assertEquals(RoomStatus.PLAYING, room.getStatus());

                GameState handState = room.getCurrentGameStateSnapshot();
                assertNotNull(handState);
                List<String> dealtSeats = handState.getPlayers().stream().map(PlayerState::getSeatId).toList();
                assertEquals(List.of("p1", "p4"), dealtSeats,
                        "Both eliminated and disconnected seats must be skipped when dealing");
                assertEquals(expectedNextDealer, room.getLastDealerSeatId(),
                        "Dealer button must skip eliminated and disconnected seats clockwise");

                // Mid-hand reconnect of disconnectedId: receives resumed=true and strictly hidden hole cards
                assertTrue(room.reconnectPlayer(disconnectedId));
                room.awaitIdle();

                RoomResumeMessage resumeMsg = broadcast.latestUserMessage(disconnectedId, RoomResumeMessage.class);
                assertNotNull(resumeMsg);
                assertTrue(resumeMsg.isResumed());

                GameStateMessage spectatorState = broadcast.latestUserMessage(disconnectedId, GameStateMessage.class);
                assertNotNull(spectatorState);
                for (PlayerView pv : spectatorState.getPlayers()) {
                    assertTrue(pv.getHoleCards() == null || pv.getHoleCards().isEmpty(),
                            "Reconnected mid-hand spectator must NEVER see active players' hole cards");
                }

                // Finish this hand; disconnectedId is now online and must automatically rejoin the next hand
                foldUntilSettled(room);
                assertEquals(RoomStatus.WAITING, room.getStatus());

                room.startNewHand("p1");
                room.awaitIdle();
                GameState rejoinedHand = room.getCurrentGameStateSnapshot();
                List<String> rejoinedSeats = rejoinedHand.getPlayers().stream().map(PlayerState::getSeatId).toList();
                assertEquals(3, rejoinedSeats.size(), "Reconnected player must rejoin next hand while eliminated stays out");
                assertTrue(rejoinedSeats.contains(disconnectedId));
                assertFalse(rejoinedSeats.contains(eliminatedId));
            } finally {
                room.close();
            }
        } finally {
            aiExec.shutdownNow();
            ioExec.shutdownNow();
            scheduler.shutdownNow();
        }
    }
}
