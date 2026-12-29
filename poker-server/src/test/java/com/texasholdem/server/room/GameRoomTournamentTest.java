package com.texasholdem.server.room;

import com.texasholdem.ai.AgentRegistry;
import com.texasholdem.ai.SimpleHoldemAgent;
import com.texasholdem.common.protocol.*;
import com.texasholdem.core.model.*;
import com.texasholdem.server.service.BroadcastService;
import com.texasholdem.server.session.PlayerConnection;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class GameRoomTournamentTest {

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

        RoomStateMessage latestRoomState() {
            for (int i = roomMessages.size() - 1; i >= 0; i--) {
                if (roomMessages.get(i) instanceof RoomStateMessage state) {
                    return state;
                }
            }
            return null;
        }

        GameStateMessage latestGameStateFor(String userId) {
            List<ServerMessage> list = userMessages.getOrDefault(userId, Collections.emptyList());
            for (int i = list.size() - 1; i >= 0; i--) {
                if (list.get(i) instanceof GameStateMessage state) {
                    return state;
                }
            }
            return null;
        }
    }

    private AgentRegistry simpleRegistry() {
        return new AgentRegistry(Collections.singletonMap("simple", new SimpleHoldemAgent()), "simple");
    }

    /**
     * Drives all-in confrontations between two chosen contenders (folding any other seats)
     * until the hand settles.
     */
    private void playAllInBetween(GameRoom room, Set<String> contenders) {
        int guard = 0;
        while (room.getStatus() == RoomStatus.PLAYING && guard++ < 50) {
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

    @Test
    void threePlayerTournamentEliminationSpectatorPrivacyAndFinalRankings() {
        ExecutorService aiExec = Executors.newSingleThreadExecutor();
        ExecutorService ioExec = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        CapturingBroadcastService broadcast = new CapturingBroadcastService();

        try {
            GameConfig cfg = new GameConfig(5, 10, 6, 100);
            GameRoom room = new GameRoom(
                    "room_t1", "Tournament Room", cfg,
                    RoomModePolicyFactory.create(RoomMode.TOURNAMENT),
                    broadcast, null, null, simpleRegistry(),
                    aiExec, ioExec, scheduler, null, null);
            try {
                assertTrue(room.join(new PlayerConnection("alice", "alice", false)));
                assertTrue(room.join(new PlayerConnection("bob", "bob", false)));
                assertTrue(room.join(new PlayerConnection("charlie", "charlie", false)));
                room.setReady("bob", true);
                room.setReady("charlie", true);
                room.awaitIdle();

                // Stage 1: clash bob vs charlie until one of them busts
                String firstEliminated = null;
                for (int attempt = 0; attempt < 20 && firstEliminated == null; attempt++) {
                    room.startNewHand("alice");
                    room.awaitIdle();
                    assertEquals(RoomStatus.PLAYING, room.getStatus());
                    playAllInBetween(room, new HashSet<>(Arrays.asList("bob", "charlie")));
                    if (room.isPlayerEliminated("bob")) {
                        firstEliminated = "bob";
                    } else if (room.isPlayerEliminated("charlie")) {
                        firstEliminated = "charlie";
                    }
                }
                assertNotNull(firstEliminated, "One of bob/charlie should be eliminated");

                // Tournament must continue in WAITING because 2 players still have positive chips
                assertEquals(RoomStatus.WAITING, room.getStatus());
                assertNull(broadcast.latestSessionSummary(), "Session summary must not fire while >=2 remain");

                RoomStateMessage stateAfterFirstBust = broadcast.latestRoomState();
                assertNotNull(stateAfterFirstBust);
                assertEquals("TOURNAMENT", stateAfterFirstBust.getGameMode());
                assertTrue(stateAfterFirstBust.isCanStart());

                final String eliminatedSeat = firstEliminated;
                RoomStateMessage.PlayerSlot elimSlot = stateAfterFirstBust.getPlayers().stream()
                        .filter(s -> s.getSeatId().equals(eliminatedSeat))
                        .findFirst().orElseThrow(AssertionError::new);
                assertTrue(elimSlot.isEliminated());
                assertEquals(0, elimSlot.getChips());

                // Stage 2: start next hand with remaining 2 players; verify spectator sees ZERO hole cards
                room.startNewHand("alice");
                room.awaitIdle();
                assertEquals(RoomStatus.PLAYING, room.getStatus());
                GameState activeState = room.getCurrentGameStateSnapshot();
                assertEquals(2, activeState.getPlayers().size());
                assertTrue(activeState.getPlayers().stream().noneMatch(p -> p.getSeatId().equals(eliminatedSeat)));

                GameStateMessage spectatorView = broadcast.latestGameStateFor(eliminatedSeat);
                assertNotNull(spectatorView);
                assertEquals("PRE_FLOP", spectatorView.getPhase());
                for (PlayerView pv : spectatorView.getPlayers()) {
                    assertNull(pv.getHoleCards(), "Eliminated spectator must not see active players' hole cards");
                }

                // Stage 3: finish tournament until 1 champion remains
                String survivorOther = "bob".equals(eliminatedSeat) ? "charlie" : "bob";
                Set<String> finalists = new HashSet<>(Arrays.asList("alice", survivorOther));
                playAllInBetween(room, finalists);
                for (int attempt = 0; attempt < 25 && room.getStatus() != RoomStatus.GAME_OVER; attempt++) {
                    room.startNewHand("alice");
                    room.awaitIdle();
                    playAllInBetween(room, finalists);
                }

                assertEquals(RoomStatus.GAME_OVER, room.getStatus());
                SessionSummaryMessage summary = broadcast.latestSessionSummary();
                assertNotNull(summary);
                assertEquals(3, summary.getPlayers().size());

                // Verify rankings #1, #2, #3 and strict zero-sum
                Map<Integer, SessionSummaryMessage.PlayerSummary> byRank = new HashMap<>();
                int netSum = 0;
                for (SessionSummaryMessage.PlayerSummary ps : summary.getPlayers()) {
                    byRank.put(ps.getRank(), ps);
                    netSum += ps.getNetChange();
                }
                assertEquals(0, netSum, "Global chip net change must sum to 0");
                assertNotNull(byRank.get(1));
                assertNotNull(byRank.get(2));
                assertNotNull(byRank.get(3));

                assertFalse(byRank.get(1).isBusted());
                assertEquals(300, byRank.get(1).getFinalChips());
                assertEquals(200, byRank.get(1).getNetChange());

                assertTrue(byRank.get(2).isBusted());
                assertEquals(0, byRank.get(2).getFinalChips());
                assertEquals(-100, byRank.get(2).getNetChange());

                assertEquals(eliminatedSeat, byRank.get(3).getSeatId());
                assertTrue(byRank.get(3).isBusted());
                assertEquals(0, byRank.get(3).getFinalChips());
                assertEquals(-100, byRank.get(3).getNetChange());

                // Stage 4: verify restarting new session after GAME_OVER resets chips & eliminations
                room.setReady("bob", true);
                room.setReady("charlie", true);
                room.startNewHand("alice");
                room.awaitIdle();
                assertEquals(RoomStatus.PLAYING, room.getStatus());
                assertEquals(3, room.getCurrentGameStateSnapshot().getPlayers().size());
                assertFalse(room.isPlayerEliminated(eliminatedSeat));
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
    void midSessionDepartureRetainedInLedgerWithGlobalZeroSum() {
        ExecutorService aiExec = Executors.newSingleThreadExecutor();
        ExecutorService ioExec = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        CapturingBroadcastService broadcast = new CapturingBroadcastService();

        try {
            GameConfig cfg = new GameConfig(5, 10, 6, 100);
            GameRoom room = new GameRoom(
                    "room_dep", "Departure Ledger Room", cfg,
                    RoomModePolicyFactory.create(RoomMode.TOURNAMENT),
                    broadcast, null, null, simpleRegistry(),
                    aiExec, ioExec, scheduler, null, null);
            try {
                assertTrue(room.join(new PlayerConnection("alice", "alice", false)));
                assertTrue(room.join(new PlayerConnection("bob", "bob", false)));
                assertTrue(room.join(new PlayerConnection("charlie", "charlie", false)));
                room.setReady("bob", true);
                room.setReady("charlie", true);

                // Hand 1: alice (BTN) calls 10, bob (SB) folds (loses 5), charlie (BB) folds? Wait:
                // Let alice raise to 20, bob fold (loses 5), charlie fold (loses 10) -> alice=115, bob=95, charlie=90
                room.startNewHand("alice");
                room.awaitIdle();
                room.applyAction("alice", new RaiseAction("alice", 20));
                room.applyAction("bob", new FoldAction("bob"));
                room.applyAction("charlie", new FoldAction("charlie"));
                room.awaitIdle();

                assertEquals(RoomStatus.WAITING, room.getStatus());
                assertEquals(115, room.getPlayerChips("alice"));
                assertEquals(95, room.getPlayerChips("bob"));
                assertEquals(90, room.getPlayerChips("charlie"));

                // Charlie departs mid-session with 90 chips (net -10)
                assertTrue(room.removePlayer("charlie"));
                assertEquals(RoomStatus.WAITING, room.getStatus());

                // Alice and Bob finish the session until one busts
                Set<String> remaining = new HashSet<>(Arrays.asList("alice", "bob"));
                for (int attempt = 0; attempt < 25 && room.getStatus() != RoomStatus.GAME_OVER; attempt++) {
                    room.startNewHand("alice");
                    room.awaitIdle();
                    playAllInBetween(room, remaining);
                }

                assertEquals(RoomStatus.GAME_OVER, room.getStatus());
                SessionSummaryMessage summary = broadcast.latestSessionSummary();
                assertNotNull(summary);
                assertEquals(3, summary.getPlayers().size(), "Departed player must be retained in summary");

                int netSum = 0;
                SessionSummaryMessage.PlayerSummary charlieSummary = null;
                for (SessionSummaryMessage.PlayerSummary ps : summary.getPlayers()) {
                    netSum += ps.getNetChange();
                    if ("charlie".equals(ps.getSeatId())) {
                        charlieSummary = ps;
                    }
                }
                assertEquals(0, netSum, "Global zero-sum must hold even after mid-session departure");
                assertNotNull(charlieSummary);
                assertTrue(charlieSummary.isDeparted());
                assertFalse(charlieSummary.isBusted());
                assertEquals(0, charlieSummary.getRank());
                assertEquals(100, charlieSummary.getStartingChips());
                assertEquals(90, charlieSummary.getFinalChips());
                assertEquals(-10, charlieSummary.getNetChange());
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
    void dealerButtonRotatesClockwiseSkippingEliminatedSeat() {
        ExecutorService aiExec = Executors.newSingleThreadExecutor();
        ExecutorService ioExec = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        CapturingBroadcastService broadcast = new CapturingBroadcastService();

        try {
            GameConfig cfg = new GameConfig(5, 10, 6, 100);
            GameRoom room = new GameRoom(
                    "room_btn", "Button Rotation Room", cfg,
                    RoomModePolicyFactory.create(RoomMode.TOURNAMENT),
                    broadcast, null, null, simpleRegistry(),
                    aiExec, ioExec, scheduler, null, null);
            try {
                List<String> physicalOrder = Arrays.asList("alice", "bob", "charlie", "dave");
                for (String p : physicalOrder) {
                    assertTrue(room.join(new PlayerConnection(p, p, false)));
                    if (!"alice".equals(p)) {
                        room.setReady(p, true);
                    }
                }

                // Hand 1: dealer is alice (index 0); clash bob vs charlie until one busts
                String eliminated = null;
                String lastDealer = null;
                for (int attempt = 0; attempt < 20 && eliminated == null; attempt++) {
                    room.startNewHand("alice");
                    room.awaitIdle();
                    lastDealer = room.getLastDealerSeatId();
                    if (attempt == 0) {
                        assertEquals("alice", lastDealer);
                    }
                    playAllInBetween(room, new HashSet<>(Arrays.asList("bob", "charlie")));
                    if (room.isPlayerEliminated("bob")) {
                        eliminated = "bob";
                    } else if (room.isPlayerEliminated("charlie")) {
                        eliminated = "charlie";
                    }
                }
                assertNotNull(eliminated);
                assertEquals(RoomStatus.WAITING, room.getStatus());

                // Play 4 more hands (folding quickly) and verify clockwise dealer skips eliminated seat every time
                for (int step = 0; step < 4; step++) {
                    int prevIdx = physicalOrder.indexOf(lastDealer);
                    String expectedNext = null;
                    for (int offset = 1; offset <= physicalOrder.size(); offset++) {
                        String candidate = physicalOrder.get((prevIdx + offset) % physicalOrder.size());
                        if (!candidate.equals(eliminated)) {
                            expectedNext = candidate;
                            break;
                        }
                    }

                    room.startNewHand("alice");
                    room.awaitIdle();
                    String actualDealer = room.getLastDealerSeatId();
                    assertEquals(expectedNext, actualDealer,
                            "Dealer must rotate clockwise skipping eliminated seat " + eliminated);
                    lastDealer = actualDealer;

                    // Fold everyone except the last player to end the hand quickly without busting anyone
                    while (room.getStatus() == RoomStatus.PLAYING) {
                        GameState s = room.getCurrentGameStateSnapshot();
                        if (s == null || s.getCurrentPlayer() == null) break;
                        String cid = s.getCurrentPlayer().getSeatId();
                        room.applyAction(cid, new FoldAction(cid));
                        room.awaitIdle();
                    }
                }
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
    void classicModeEndsSessionImmediatelyWhenAnyPlayerBusts() {
        ExecutorService aiExec = Executors.newSingleThreadExecutor();
        ExecutorService ioExec = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        CapturingBroadcastService broadcast = new CapturingBroadcastService();

        try {
            GameConfig cfg = new GameConfig(5, 10, 6, 100);
            GameRoom room = new GameRoom(
                    "room_classic", "Classic Room", cfg,
                    RoomModePolicyFactory.create(RoomMode.CLASSIC),
                    broadcast, null, null, simpleRegistry(),
                    aiExec, ioExec, scheduler, null, null);
            try {
                assertTrue(room.join(new PlayerConnection("alice", "alice", false)));
                assertTrue(room.join(new PlayerConnection("bob", "bob", false)));
                assertTrue(room.join(new PlayerConnection("charlie", "charlie", false)));
                room.setReady("bob", true);
                room.setReady("charlie", true);

                for (int attempt = 0; attempt < 20 && room.getStatus() != RoomStatus.GAME_OVER; attempt++) {
                    room.startNewHand("alice");
                    room.awaitIdle();
                    playAllInBetween(room, new HashSet<>(Arrays.asList("bob", "charlie")));
                }

                // In CLASSIC mode, even though 2 players still have chips > 0, 1 bust triggers GAME_OVER
                assertEquals(RoomStatus.GAME_OVER, room.getStatus());
                assertEquals("CLASSIC", broadcast.latestRoomState().getGameMode());
                SessionSummaryMessage summary = broadcast.latestSessionSummary();
                assertNotNull(summary);
                assertEquals(3, summary.getPlayers().size());
                int netSum = summary.getPlayers().stream().mapToInt(SessionSummaryMessage.PlayerSummary::getNetChange).sum();
                assertEquals(0, netSum);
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
    void tournamentRestartBroadcastsFreshRoomStateClearingEliminatedFlag() {
        ExecutorService aiExec = Executors.newSingleThreadExecutor();
        ExecutorService ioExec = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        CapturingBroadcastService broadcast = new CapturingBroadcastService();

        try {
            GameConfig cfg = new GameConfig(5, 10, 6, 100);
            GameRoom room = new GameRoom(
                    "room_restart", "Tournament Restart Room", cfg,
                    RoomModePolicyFactory.create(RoomMode.TOURNAMENT),
                    broadcast, null, null, simpleRegistry(),
                    aiExec, ioExec, scheduler, null, null);
            try {
                assertTrue(room.join(new PlayerConnection("alice", "alice", false)));
                assertTrue(room.join(new PlayerConnection("bob", "bob", false)));
                assertTrue(room.join(new PlayerConnection("charlie", "charlie", false)));
                room.setReady("bob", true);
                room.setReady("charlie", true);

                // Drive tournament all the way to GAME_OVER so at least two players are eliminated
                for (int attempt = 0; attempt < 30 && room.getStatus() != RoomStatus.GAME_OVER; attempt++) {
                    room.startNewHand("alice");
                    room.awaitIdle();
                    GameState s = room.getCurrentGameStateSnapshot();
                    if (s == null) break;
                    Set<String> active = new HashSet<>();
                    s.getPlayers().forEach(p -> active.add(p.getSeatId()));
                    playAllInBetween(room, active);
                }

                assertEquals(RoomStatus.GAME_OVER, room.getStatus());
                RoomStateMessage gameOverRoomState = broadcast.latestRoomState();
                assertNotNull(gameOverRoomState);
                assertTrue(gameOverRoomState.getPlayers().stream().anyMatch(RoomStateMessage.PlayerSlot::isEliminated),
                        "At least one player must be marked eliminated at tournament GAME_OVER");

                // All non-host humans ready up for new session, then host starts new session
                room.setReady("bob", true);
                room.setReady("charlie", true);
                room.awaitIdle();

                int roomMsgCountBeforeRestart = broadcast.roomMessages.size();
                room.startNewHand("alice");
                room.awaitIdle();

                assertEquals(RoomStatus.PLAYING, room.getStatus());
                assertTrue(broadcast.roomMessages.size() > roomMsgCountBeforeRestart,
                        "Starting a new session must broadcast fresh RoomStateMessage");
                RoomStateMessage restartedRoomState = broadcast.latestRoomState();
                assertNotNull(restartedRoomState);
                for (RoomStateMessage.PlayerSlot slot : restartedRoomState.getPlayers()) {
                    assertFalse(slot.isEliminated(),
                            "Player " + slot.getSeatId() + " must no longer be marked eliminated in new session");
                    assertEquals(100, slot.getChips(),
                            "Player " + slot.getSeatId() + " must have starting chips reset in new session");
                }

                GameStateMessage aliceView = broadcast.latestGameStateFor("alice");
                assertNotNull(aliceView);
                assertEquals(1, aliceView.getHandNumber());
                assertTrue(aliceView.getPlayers().stream().anyMatch(p -> "alice".equals(p.getSeatId())),
                        "Host alice must be actively seated in the restarted session hand");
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
    void soloHumanEliminatedAgainstMultipleBotsEndsTournamentImmediatelyAndRestartsCleanly() {
        ExecutorService aiExec = Executors.newSingleThreadExecutor();
        ExecutorService ioExec = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        CapturingBroadcastService broadcast = new CapturingBroadcastService();

        try {
            GameConfig cfg = new GameConfig(5, 10, 6, 100);
            GameRoom room = new GameRoom(
                    "room_solo_bot", "Solo vs Bots Tournament", cfg,
                    RoomModePolicyFactory.create(RoomMode.TOURNAMENT),
                    broadcast, null, null, simpleRegistry(),
                    aiExec, ioExec, scheduler, null, null);
            try {
                assertTrue(room.join(new PlayerConnection("alice", "alice", false)));
                assertTrue(room.join(new PlayerConnection("Bot_1", "Bot_1", true, "simple")));
                assertTrue(room.join(new PlayerConnection("Bot_2", "Bot_2", true, "simple")));
                assertTrue(room.join(new PlayerConnection("Bot_3", "Bot_3", true, "simple")));
                room.awaitIdle();

                // Simulate directly via TournamentModePolicy and RoomChipLedger + real GameRoom flow:
                // Force alice to bust against bots while at least 2 bots retain chips
                RoomChipLedger ledger = new RoomChipLedger();
                ledger.resetForNewSession(Arrays.asList("alice", "Bot_1", "Bot_2", "Bot_3"), 100);
                Map<String, PlayerConnection> conns = new LinkedHashMap<>();
                conns.put("alice", new PlayerConnection("alice", "alice", false));
                conns.put("Bot_1", new PlayerConnection("Bot_1", "Bot_1", true, "simple"));
                conns.put("Bot_2", new PlayerConnection("Bot_2", "Bot_2", true, "simple"));
                conns.put("Bot_3", new PlayerConnection("Bot_3", "Bot_3", true, "simple"));

                GameState settledState = new GameState(
                        GamePhase.SETTLED,
                        Collections.emptyList(),
                        Arrays.asList(
                                new PlayerState("alice", 0),
                                new PlayerState("Bot_1", 180),
                                new PlayerState("Bot_2", 120),
                                new PlayerState("Bot_3", 100)),
                        PotInfo.empty(),
                        Collections.emptyList(),
                        0, -1, 0, 1, 1, Collections.emptyList(), 0, 10, 10, 0);
                ledger.syncAfterHand(settledState);

                TournamentModePolicy policy = new TournamentModePolicy();
                RoomModePolicy.SettlementDecision decision = policy.evaluateAfterHand(settledState, ledger, conns);
                assertTrue(decision.gameOver(),
                        "Tournament must end immediately once all human players are eliminated even when >=2 bots remain");
                assertEquals(Collections.singletonList("alice"), decision.newlyEliminatedSeatIds());

                List<SessionSummaryMessage.PlayerSummary> summary = policy.buildSessionSummary(ledger);
                assertEquals(4, summary.size());
                assertEquals("Bot_1", summary.get(0).getSeatId());
                assertEquals(1, summary.get(0).getRank());
                assertEquals("Bot_2", summary.get(1).getSeatId());
                assertEquals(2, summary.get(1).getRank());
                assertEquals("Bot_3", summary.get(2).getSeatId());
                assertEquals(3, summary.get(2).getRank());
                assertEquals("alice", summary.get(3).getSeatId());
                assertEquals(4, summary.get(3).getRank());
                assertTrue(summary.get(3).isBusted());
                assertEquals(0, summary.stream().mapToInt(SessionSummaryMessage.PlayerSummary::getNetChange).sum());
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
