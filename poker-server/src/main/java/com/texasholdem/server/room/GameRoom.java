package com.texasholdem.server.room;

import com.texasholdem.ai.AgentDecision;
import com.texasholdem.ai.AgentRegistry;
import com.texasholdem.ai.BuiltinAgent;
import com.texasholdem.ai.HintAdvisor;
import com.texasholdem.ai.HintResult;
import com.texasholdem.ai.algo.GameStateSanitizer;
import com.texasholdem.common.protocol.*;
import com.texasholdem.core.engine.GameEngine;
import com.texasholdem.core.model.*;
import com.texasholdem.server.config.RoomTimeoutConfig;
import com.texasholdem.server.metrics.PokerMetrics;
import com.texasholdem.server.replay.ReplayRecorder;
import com.texasholdem.server.service.BroadcastService;
import com.texasholdem.server.service.DecisionTelemetryMapper;
import com.texasholdem.server.service.GameStateProjection;
import com.texasholdem.server.session.PlayerConnection;
import com.texasholdem.server.stats.PlayerStatsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

public class GameRoom {
    private static final Logger log = LoggerFactory.getLogger(GameRoom.class);
    private static final long AI_THINK_DELAY_MS = 500L;

    /**
     * Per-seat disconnect & turn-timeout state, mutated exclusively on the room actor thread.
     */
    private static final class SeatRuntimeState {
        boolean connected = true;
        boolean shortenedTurnTimeout = false;
        boolean disconnectedGraceTurnPending = false;
        ScheduledFuture<?> disconnectGraceTask;

        void cancelGraceTask() {
            if (disconnectGraceTask != null) {
                disconnectGraceTask.cancel(false);
                disconnectGraceTask = null;
            }
        }
    }

    private final String roomId;
    private final String name;
    private final GameConfig gameConfig;
    private final VirtualThreadRoomActor actor;
    private final Map<String, PlayerConnection> connections = new LinkedHashMap<>();
    private final Map<String, SeatRuntimeState> seatStates = new LinkedHashMap<>();
    private final Map<String, Integer> playerChips = new LinkedHashMap<>();
    private final Set<String> readyPlayers = new LinkedHashSet<>();
    private final GameEngine engine = new GameEngine();
    private final HintAdvisor hintAdvisor = new HintAdvisor();
    private final AgentRegistry agentRegistry;
    private final BroadcastService broadcastService;
    private final ReplayRecorder replayRecorder;
    private final PlayerStatsService statsService;
    private final ExecutorService aiExecutor;
    private final ExecutorService ioExecutor;
    private final ScheduledExecutorService turnScheduler;
    private final Consumer<String> onRoomClosed;
    private final Consumer<String> onPlayerExpired;
    private final PokerMetrics metrics;
    private final RoomTimeoutConfig timeoutConfig;

    private GameState currentGameState;
    private GameResultMessage lastGameResult;
    private SessionSummaryMessage lastSessionSummary;
    private volatile RoomStatus status = RoomStatus.WAITING;
    private volatile int playerCountSnapshot = 0;
    private int dealerPosition = 0;
    private int handNumber = 0;
    private long sessionStartTime;
    private String sessionId;
    private String hostId;
    private Map<String, Integer> startingChipsThisHand = new LinkedHashMap<>();
    private Map<String, Integer> sessionStartingChips = new LinkedHashMap<>();
    private final List<GameResultMessage.AiDecisionView> aiDecisionsThisHand = new ArrayList<>();
    private int lastPotAmount = 0;
    private long turnSequence = 0;
    private long currentTurnDeadlineEpochMs = 0L;
    private int currentTurnHandNumber = -1;
    private String currentTurnSeatId = null;
    private ScheduledFuture<?> pendingTurnTask;
    private CompletableFuture<Void> lastIoTask = CompletableFuture.completedFuture(null);

    public GameRoom(String roomId, String name, GameConfig gameConfig,
                    BroadcastService broadcastService, ReplayRecorder replayRecorder,
                    PlayerStatsService statsService,
                    BuiltinAgent simpleAgent, BuiltinAgent grpcAgent,
                    ExecutorService aiExecutor, ExecutorService ioExecutor,
                    ScheduledExecutorService turnScheduler,
                    Consumer<String> onRoomClosed) {
        this(roomId, name, gameConfig, broadcastService, replayRecorder, statsService,
                buildLegacyRegistry(simpleAgent, grpcAgent), aiExecutor, ioExecutor, turnScheduler, onRoomClosed);
    }

    public GameRoom(String roomId, String name, GameConfig gameConfig,
                    BroadcastService broadcastService, ReplayRecorder replayRecorder,
                    PlayerStatsService statsService,
                    AgentRegistry agentRegistry,
                    ExecutorService aiExecutor, ExecutorService ioExecutor,
                    ScheduledExecutorService turnScheduler,
                    Consumer<String> onRoomClosed) {
        this(roomId, name, gameConfig, broadcastService, replayRecorder, statsService,
                agentRegistry, aiExecutor, ioExecutor, turnScheduler, onRoomClosed, PokerMetrics.noop());
    }

    public GameRoom(String roomId, String name, GameConfig gameConfig,
                    BroadcastService broadcastService, ReplayRecorder replayRecorder,
                    PlayerStatsService statsService,
                    AgentRegistry agentRegistry,
                    ExecutorService aiExecutor, ExecutorService ioExecutor,
                    ScheduledExecutorService turnScheduler,
                    Consumer<String> onRoomClosed,
                    PokerMetrics metrics) {
        this(roomId, name, gameConfig, broadcastService, replayRecorder, statsService,
                agentRegistry, aiExecutor, ioExecutor, turnScheduler, onRoomClosed,
                metrics, RoomTimeoutConfig.defaults(), null);
    }

    public GameRoom(String roomId, String name, GameConfig gameConfig,
                    BroadcastService broadcastService, ReplayRecorder replayRecorder,
                    PlayerStatsService statsService,
                    AgentRegistry agentRegistry,
                    ExecutorService aiExecutor, ExecutorService ioExecutor,
                    ScheduledExecutorService turnScheduler,
                    Consumer<String> onRoomClosed,
                    PokerMetrics metrics,
                    RoomTimeoutConfig timeoutConfig,
                    Consumer<String> onPlayerExpired) {
        this.roomId = roomId;
        this.name = name;
        this.gameConfig = gameConfig;
        this.actor = new VirtualThreadRoomActor(roomId);
        this.broadcastService = broadcastService;
        this.replayRecorder = replayRecorder;
        this.statsService = statsService;
        this.agentRegistry = agentRegistry;
        this.aiExecutor = aiExecutor;
        this.ioExecutor = ioExecutor;
        this.turnScheduler = turnScheduler;
        this.onRoomClosed = onRoomClosed;
        this.onPlayerExpired = onPlayerExpired;
        this.metrics = metrics != null ? metrics : PokerMetrics.noop();
        this.timeoutConfig = timeoutConfig != null ? timeoutConfig : RoomTimeoutConfig.defaults();
    }

    private static AgentRegistry buildLegacyRegistry(BuiltinAgent simpleAgent, BuiltinAgent grpcAgent) {
        Map<String, BuiltinAgent> map = new LinkedHashMap<>();
        if (simpleAgent != null) {
            map.put("simple", simpleAgent);
        }
        if (grpcAgent != null) {
            map.put("react", grpcAgent);
        }
        return new AgentRegistry(map, "simple");
    }

    public boolean join(PlayerConnection connection) {
        return actor.ask(() -> {
            if (status != RoomStatus.WAITING && status != RoomStatus.GAME_OVER) return false;
            if (connections.size() >= gameConfig.getMaxPlayers()) return false;
            if (connections.containsKey(connection.getUserId())) return false;

            connections.put(connection.getUserId(), connection);
            seatStates.put(connection.getUserId(), new SeatRuntimeState());
            playerChips.put(connection.getUserId(), gameConfig.getStartingChips());
            playerCountSnapshot = connections.size();

            if (hostId == null && !connection.isAiAgent()) {
                hostId = connection.getUserId();
                readyPlayers.add(connection.getUserId());
            }

            if (connection.isAiAgent()) {
                readyPlayers.add(connection.getUserId());
            }

            broadcastRoomState();
            return true;
        }, false);
    }

    /**
     * Marks a human player as temporarily disconnected and starts their grace period timer.
     * Hands over host immediately if another connected human is seated; otherwise keeps room alive.
     */
    public boolean markDisconnected(String userId) {
        return actor.ask(() -> {
            if (status == RoomStatus.CLOSED) return false;
            PlayerConnection conn = connections.get(userId);
            if (conn == null || conn.isAiAgent()) return false;

            SeatRuntimeState seatState = seatStates.computeIfAbsent(userId, k -> new SeatRuntimeState());
            if (!seatState.connected) {
                return false;
            }

            seatState.connected = false;
            metrics.recordPlayerDisconnected();

            boolean isCurrentActor = status == RoomStatus.PLAYING
                    && currentGameState != null
                    && currentGameState.getCurrentPlayer() != null
                    && userId.equals(currentGameState.getCurrentPlayer().getSeatId());

            if (isCurrentActor) {
                // Keep existing currentTurnDeadlineEpochMs unchanged (Turn Budget Invariant),
                // and mark subsequent turns shortened to disconnectedTurnTimeoutMs.
                seatState.shortenedTurnTimeout = true;
                seatState.disconnectedGraceTurnPending = false;
            } else if (!seatState.shortenedTurnTimeout) {
                // First turn after disconnect keeps full humanTurnTimeoutMs (30s)
                seatState.disconnectedGraceTurnPending = true;
            }

            // Immediate host handover if another connected human is in the room
            if (userId.equals(hostId)) {
                String nextHost = findNextConnectedHuman(userId);
                if (nextHost != null) {
                    hostId = nextHost;
                    readyPlayers.add(nextHost);
                    log.info("Host {} disconnected in room {}; handed over host to {}", userId, roomId, nextHost);
                }
            }

            seatState.cancelGraceTask();
            seatState.disconnectGraceTask = turnScheduler.schedule(
                    () -> onDisconnectGraceExpired(userId),
                    timeoutConfig.disconnectGraceMs(),
                    TimeUnit.MILLISECONDS);

            broadcastRoomState();
            if (currentGameState != null
                    && (status == RoomStatus.PLAYING || currentGameState.getPhase() == GamePhase.SETTLED)) {
                broadcastGameState();
            }
            return true;
        }, false);
    }

    /**
     * Reconnects a seated human player (or refreshes their snapshot on page reload / resume).
     * Cancels any grace timer, restores connected state, and unicasts full room/game snapshot
     * plus ActionRequiredMessage with true remaining turn time (never extended).
     */
    public boolean reconnectPlayer(String userId) {
        Boolean resumed = actor.ask(() -> {
            if (status == RoomStatus.CLOSED || !connections.containsKey(userId)) {
                return false;
            }

            SeatRuntimeState seatState = seatStates.computeIfAbsent(userId, k -> new SeatRuntimeState());
            boolean wasDisconnected = !seatState.connected;
            seatState.cancelGraceTask();
            seatState.connected = true;
            seatState.shortenedTurnTimeout = false;
            seatState.disconnectedGraceTurnPending = false;

            if (wasDisconnected) {
                metrics.recordPlayerReconnected();
            }

            // Broadcast updated connection state to room
            broadcastRoomState();

            // Unicast resume confirmation & snapshots to reconnecting player
            broadcastService.sendToUser(userId, "/queue/room-resume",
                    new RoomResumeMessage(true, roomId, name, null));
            broadcastService.sendToUser(userId, "/queue/room-state", buildRoomStateMessage());

            if (currentGameState != null) {
                Map<String, String> agentTypeMap = buildAgentTypeMap();
                Set<String> disconnectedSeats = collectDisconnectedSeats();
                GameStateMessage stateMsg = GameStateProjection.toPlayerView(
                        roomId, currentGameState, userId, agentTypeMap, disconnectedSeats);
                broadcastService.sendToUser(userId, "/queue/game-state", stateMsg);

                if (wasDisconnected) {
                    broadcastGameStateExcept(userId, agentTypeMap, disconnectedSeats);
                }

                if (currentGameState.getPhase() == GamePhase.SETTLED && lastGameResult != null) {
                    broadcastService.sendToUser(userId, "/queue/game-result", lastGameResult);
                }

                if (status == RoomStatus.PLAYING) {
                    PlayerState current = currentGameState.getCurrentPlayer();
                    if (current != null && current.getSeatId().equals(userId)
                            && currentTurnHandNumber == handNumber
                            && userId.equals(currentTurnSeatId)
                            && currentTurnDeadlineEpochMs > 0L) {
                        // Strict Turn Budget Invariant: never extend deadline on reconnect
                        long remainingMs = Math.max(0L, currentTurnDeadlineEpochMs - System.currentTimeMillis());
                        ActionRequiredMessage actionMsg = buildActionRequiredMessage(
                                currentGameState, current, (int) Math.min(Integer.MAX_VALUE, remainingMs));
                        broadcastService.sendToUser(userId, "/queue/action-required", actionMsg);
                    }
                }
            }

            if (status == RoomStatus.GAME_OVER && lastSessionSummary != null) {
                broadcastService.sendToUser(userId, "/queue/session-summary", lastSessionSummary);
            }

            return true;
        }, null);

        if (!Boolean.TRUE.equals(resumed)) {
            broadcastService.sendToUser(userId, "/queue/room-resume",
                    new RoomResumeMessage(false, roomId, name, "GRACE_EXPIRED_OR_CLOSED"));
            return false;
        }
        return true;
    }

    private void onDisconnectGraceExpired(String userId) {
        RemovalOutcome outcome = actor.ask(() -> {
            if (status == RoomStatus.CLOSED || !connections.containsKey(userId)) {
                return new RemovalOutcome(false, false, null, null);
            }
            SeatRuntimeState seatState = seatStates.get(userId);
            if (seatState == null || seatState.connected) {
                // Reconnected in time — idempotent no-op
                return new RemovalOutcome(false, false, null, null);
            }
            log.info("Disconnect grace expired for user {} in room {}; removing player", userId, roomId);
            metrics.recordPlayerDisconnectExpired();
            return removePlayerInActor(userId, true);
        }, new RemovalOutcome(false, false, null, null));

        finalizeRemovalOutsideActor(userId, outcome, true);
    }

    private record RemovalOutcome(boolean removed, boolean closed, String closedSessionId,
                                  CompletableFuture<Void> priorIoTask) {}

    public boolean removePlayer(String userId) {
        RemovalOutcome outcome = actor.ask(() -> removePlayerInActor(userId, false),
                new RemovalOutcome(false, false, null, null));
        finalizeRemovalOutsideActor(userId, outcome, false);
        return outcome.removed();
    }

    private RemovalOutcome removePlayerInActor(String userId, boolean useSafeFallback) {
        if (!connections.containsKey(userId)) {
            return new RemovalOutcome(false, false, null, null);
        }

        SeatRuntimeState removedState = seatStates.remove(userId);
        if (removedState != null) {
            removedState.cancelGraceTask();
        }

        // If a player leaves mid-hand while it is their turn, act for them first so the hand does not stall
        if (status == RoomStatus.PLAYING && currentGameState != null) {
            PlayerState current = currentGameState.getCurrentPlayer();
            if (current != null && current.getSeatId().equals(userId)) {
                Action fallback = useSafeFallback
                        ? safeFallbackAction(currentGameState, current)
                        : new FoldAction(userId);
                applyActionInternal(userId, fallback, null, true);
            }
        }

        connections.remove(userId);
        playerChips.remove(userId);
        readyPlayers.remove(userId);

        if (userId.equals(hostId)) {
            String nextHost = findNextConnectedHuman(userId);
            if (nextHost == null) {
                nextHost = connections.entrySet().stream()
                        .filter(e -> !e.getValue().isAiAgent())
                        .map(Map.Entry::getKey)
                        .findFirst()
                        .orElse(null);
            }
            hostId = nextHost;
            if (hostId != null) {
                readyPlayers.add(hostId);
            }
        }

        boolean closed = false;
        String closedSessionId = null;
        CompletableFuture<Void> priorIoTask = null;
        long humanCount = connections.values().stream().filter(c -> !c.isAiAgent()).count();
        if (humanCount == 0) {
            cancelPendingTurnTask();
            clearTurnDeadline();
            cancelAllGraceTasks();
            connections.clear();
            seatStates.clear();
            status = RoomStatus.CLOSED;
            closed = true;
            closedSessionId = sessionId;
            priorIoTask = lastIoTask;
        }
        playerCountSnapshot = connections.size();

        broadcastRoomState();
        return new RemovalOutcome(true, closed, closedSessionId, priorIoTask);
    }

    private void finalizeRemovalOutsideActor(String userId, RemovalOutcome outcome, boolean expired) {
        if (!outcome.removed()) {
            return;
        }
        if (outcome.closed()) {
            actor.stop();
            if (replayRecorder != null && outcome.closedSessionId() != null) {
                final String finalSessionId = outcome.closedSessionId();
                outcome.priorIoTask().thenRunAsync(() -> replayRecorder.onSessionEnded(finalSessionId), ioExecutor);
            }
            if (onRoomClosed != null) {
                onRoomClosed.accept(roomId);
            }
        }
        if (expired && onPlayerExpired != null) {
            onPlayerExpired.accept(userId);
        }
    }

    public void setReady(String userId, boolean ready) {
        actor.tell(() -> {
            if (status != RoomStatus.WAITING && status != RoomStatus.GAME_OVER) return;
            if (!connections.containsKey(userId)) return;
            if (connections.get(userId).isAiAgent()) return;

            if (ready) {
                readyPlayers.add(userId);
            } else {
                readyPlayers.remove(userId);
            }
            broadcastRoomState();
        });
    }

    public boolean addBot(String requestedBy, String agentType) {
        final String requestedType = agentType;
        return actor.ask(() -> {
            if (!requestedBy.equals(hostId)) return false;
            if (status != RoomStatus.WAITING && status != RoomStatus.GAME_OVER) return false;

            String resolvedType = (requestedType == null || requestedType.trim().isEmpty())
                    ? agentRegistry.getDefaultType()
                    : requestedType;

            if (!agentRegistry.contains(resolvedType)) {
                String msg = "react".equals(resolvedType)
                        ? "ReAct Agent is not available. Please check the Python agent server."
                        : "Agent type '" + resolvedType + "' is not available.";
                broadcastService.sendToUser(requestedBy, "/queue/error",
                        new ErrorMessage(msg, "AGENT_UNAVAILABLE"));
                return false;
            }

            long botCount = connections.values().stream().filter(PlayerConnection::isAiAgent).count();
            if (connections.size() >= gameConfig.getMaxPlayers()) return false;

            int botNum = (int) botCount + 1;
            String botId = "Bot_" + botNum;
            while (connections.containsKey(botId)) {
                botNum++;
                botId = "Bot_" + botNum;
            }

            PlayerConnection bot = new PlayerConnection(botId, botId, true, resolvedType);
            connections.put(botId, bot);
            seatStates.put(botId, new SeatRuntimeState());
            playerChips.put(botId, gameConfig.getStartingChips());
            readyPlayers.add(botId);
            playerCountSnapshot = connections.size();

            broadcastRoomState();
            return true;
        }, false);
    }

    public boolean removeBot(String requestedBy, String botId) {
        return actor.ask(() -> {
            if (!requestedBy.equals(hostId)) return false;
            if (status != RoomStatus.WAITING && status != RoomStatus.GAME_OVER) return false;

            PlayerConnection bot = connections.get(botId);
            if (bot == null || !bot.isAiAgent()) return false;

            connections.remove(botId);
            seatStates.remove(botId);
            playerChips.remove(botId);
            readyPlayers.remove(botId);
            playerCountSnapshot = connections.size();

            broadcastRoomState();
            return true;
        }, false);
    }

    public void startNewHand(String requestedBy) {
        actor.tell(() -> {
            if (!requestedBy.equals(hostId)) return;
            if (!isSeatConnected(requestedBy)) return;
            if (status == RoomStatus.CLOSED || status == RoomStatus.PLAYING) return;

            boolean resettingSession = (status == RoomStatus.GAME_OVER);
            List<String> eligibleSeatIds = new ArrayList<>();
            long connectedHumans = 0;
            for (Map.Entry<String, PlayerConnection> entry : connections.entrySet()) {
                String pid = entry.getKey();
                PlayerConnection conn = entry.getValue();
                if (!conn.isAiAgent()) {
                    if (!isSeatConnected(pid)) {
                        // Disconnected player sits out without blocking the next hand
                        continue;
                    }
                    if (!readyPlayers.contains(pid)) {
                        return;
                    }
                    connectedHumans++;
                }
                int chips = resettingSession
                        ? gameConfig.getStartingChips()
                        : playerChips.getOrDefault(pid, gameConfig.getStartingChips());
                if (chips > 0) {
                    eligibleSeatIds.add(pid);
                }
            }

            if (connectedHumans < 1 || eligibleSeatIds.size() < 2) {
                return;
            }

            if (resettingSession) {
                scheduleSessionEnded(sessionId);
                sessionId = null;
                lastSessionSummary = null;
                status = RoomStatus.WAITING;
                handNumber = 0;
                dealerPosition = 0;
                sessionStartingChips.clear();
                for (String pid : playerChips.keySet()) {
                    playerChips.put(pid, gameConfig.getStartingChips());
                }
            }

            handNumber++;
            if (handNumber == 1) {
                sessionId = roomId + "_" + System.currentTimeMillis();
                sessionStartTime = System.currentTimeMillis();
                sessionStartingChips.clear();
                sessionStartingChips.putAll(playerChips);
            }

            List<PlayerState> seats = new ArrayList<>();
            Map<String, PlayerConnection> participatingConnections = new LinkedHashMap<>();
            startingChipsThisHand.clear();
            for (String seatUserId : eligibleSeatIds) {
                int chips = playerChips.getOrDefault(seatUserId, gameConfig.getStartingChips());
                startingChipsThisHand.put(seatUserId, chips);
                seats.add(new PlayerState(seatUserId, chips));
                participatingConnections.put(seatUserId, connections.get(seatUserId));
            }

            lastPotAmount = 0;
            lastGameResult = null;
            clearTurnDeadline();
            aiDecisionsThisHand.clear();
            long seed = System.nanoTime();
            currentGameState = engine.startNewHand(gameConfig, seats, dealerPosition, seed, handNumber);
            status = RoomStatus.PLAYING;
            metrics.recordHandStarted();

            if (replayRecorder != null) {
                replayRecorder.onHandStarted(sessionId, roomId, handNumber, currentGameState,
                        participatingConnections, new LinkedHashMap<>(startingChipsThisHand),
                        gameConfig.getSmallBlind(), gameConfig.getBigBlind());
            }

            if (currentGameState.getPhase() == GamePhase.SETTLED) {
                lastPotAmount = computeSettledPot(currentGameState);
                handleSettled();
            } else {
                lastPotAmount = currentGameState.getPot().getTotalPot();
                broadcastGameState();
                handleCurrentPlayer();
            }
        });
    }

    public void applyAction(String userId, Action action) {
        actor.tell(() -> applyActionInternal(userId, action, null, false));
    }

    private void applyActionInternal(String userId, Action action, AgentDecision aiDecision, boolean isTimeoutOrFallback) {
        if (currentGameState == null || status != RoomStatus.PLAYING) return;

        PlayerState current = currentGameState.getCurrentPlayer();
        if (current == null || !current.getSeatId().equals(userId)) return;

        cancelPendingTurnTask();

        try {
            currentGameState = engine.applyAction(currentGameState, action);
            if (currentGameState.getPhase() != GamePhase.SETTLED) {
                lastPotAmount = currentGameState.getPot().getTotalPot();
            } else {
                lastPotAmount = computeSettledPot(currentGameState);
            }
        } catch (IllegalArgumentException | IllegalStateException e) {
            PlayerConnection actorConn = connections.get(userId);
            if (actorConn != null && actorConn.isAiAgent()) {
                Action fallback = safeFallbackAction(currentGameState, current);
                log.warn("AI agent {} returned illegal action {} in room {} hand {} ({}); falling back to {}",
                        userId, action.getType(), roomId, handNumber, e.getMessage(), fallback.getType());
                action = fallback;
                aiDecision = null;
                currentGameState = engine.applyAction(currentGameState, action);
                if (currentGameState.getPhase() != GamePhase.SETTLED) {
                    lastPotAmount = currentGameState.getPot().getTotalPot();
                } else {
                    lastPotAmount = computeSettledPot(currentGameState);
                }
            } else {
                broadcastService.sendToUser(userId, "/queue/error",
                        new ErrorMessage(e.getMessage(), "INVALID_ACTION"));
                // Turn Time Budget Invariant: NEVER reset full timeout on INVALID_ACTION;
                // re-arm using only the remaining time before currentTurnDeadlineEpochMs.
                rearmHumanTurnWithRemainingTime(handNumber, userId);
                return;
            }
        }

        // Manual valid human action restores full 30s timeout for subsequent turns
        PlayerConnection actedConn = connections.get(userId);
        if (!isTimeoutOrFallback && actedConn != null && !actedConn.isAiAgent()) {
            SeatRuntimeState seatState = seatStates.get(userId);
            if (seatState != null) {
                seatState.shortenedTurnTimeout = false;
                seatState.disconnectedGraceTurnPending = false;
            }
        }

        clearTurnDeadline();

        if (aiDecision != null) {
            aiDecisionsThisHand.add(DecisionTelemetryMapper.toView(
                    userId, action, currentGameState.getPhase(), aiDecision));
        }

        if (replayRecorder != null) {
            replayRecorder.onActionTaken(sessionId, handNumber, action, currentGameState.getPhase(), aiDecision);
        }

        if (currentGameState.getPhase() == GamePhase.SETTLED) {
            turnSequence++;
            handleSettled();
        } else {
            turnSequence++;
            broadcastGameState();
            handleCurrentPlayer();
        }
    }

    private int computeSettledPot(GameState settledState) {
        int totalContributed = 0;
        for (PlayerState p : settledState.getPlayers()) {
            totalContributed += p.getTotalContribution();
        }
        return totalContributed;
    }

    private record HintSnapshot(GameState state, PlayerState self) {}

    public HintResult getHint(String userId) {
        HintSnapshot hs = actor.ask(() -> {
            if (currentGameState == null) return null;
            GameState sanitized = GameStateSanitizer.sanitize(currentGameState, userId);
            PlayerState self = sanitized.getPlayers().stream()
                    .filter(p -> p.getSeatId().equals(userId))
                    .findFirst().orElse(null);
            return self != null ? new HintSnapshot(sanitized, self) : null;
        }, null);
        if (hs == null) {
            return null;
        }
        return hintAdvisor.analyze(hs.state(), hs.self());
    }

    private void handleSettled() {
        cancelPendingTurnTask();
        clearTurnDeadline();
        status = RoomStatus.WAITING;
        metrics.recordHandSettled();

        final GameState settledSnapshot = currentGameState;
        final String handSessionId = sessionId;
        final int settledHandNumber = handNumber;
        final int settledPot = lastPotAmount;
        final Map<String, Integer> finalChips = new HashMap<>();
        final Map<String, Integer> startingSnapshot = new HashMap<>(startingChipsThisHand);
        final Map<String, PlayerConnection> connectionsSnapshot = new LinkedHashMap<>(connections);

        for (PlayerState p : settledSnapshot.getPlayers()) {
            if (connections.containsKey(p.getSeatId())) {
                playerChips.put(p.getSeatId(), p.getChips());
            }
            finalChips.put(p.getSeatId(), p.getChips());
        }

        // Perform replay disk write and MongoDB stats persistence outside actor in per-room order
        try {
            lastIoTask = lastIoTask.thenRunAsync(() -> {
                long ioStart = System.nanoTime();
                boolean ioSuccess = true;
                if (replayRecorder != null) {
                    try {
                        replayRecorder.onHandCompleted(handSessionId, settledHandNumber, settledSnapshot, finalChips, settledPot);
                    } catch (Exception e) {
                        ioSuccess = false;
                        log.warn("Failed to record hand replay: {}", e.getMessage());
                    }
                }
                if (statsService != null) {
                    try {
                        statsService.processHand(handSessionId, settledHandNumber, settledSnapshot,
                                connectionsSnapshot, startingSnapshot);
                    } catch (Exception e) {
                        ioSuccess = false;
                        log.warn("Failed to process player stats: {}", e.getMessage());
                    }
                }
                metrics.recordSettlementIo(ioSuccess, System.nanoTime() - ioStart);
            }, ioExecutor);
        } catch (RejectedExecutionException e) {
            metrics.recordSettlementIo(false, 0L);
            log.warn("Settlement I/O rejected for room {} hand {} (ioExecutor saturated): {}",
                    roomId, settledHandNumber, e.getMessage());
        }

        broadcastGameState();
        broadcastGameResult();

        boolean anyBusted = false;
        for (PlayerState p : settledSnapshot.getPlayers()) {
            if (p.getChips() <= 0 && connections.containsKey(p.getSeatId())) {
                log.info("Player {} busted with {} chips", p.getSeatId(), p.getChips());
                anyBusted = true;
            }
        }

        if (anyBusted) {
            status = RoomStatus.GAME_OVER;
            broadcastSessionSummary();
        } else if (!connections.isEmpty()) {
            dealerPosition = (dealerPosition + 1) % connections.size();
        }

        broadcastRoomState();
    }

    private void broadcastRoomState() {
        RoomStateMessage msg = buildRoomStateMessage();
        broadcastService.sendToRoom(roomId, msg);
    }

    public void sendRoomStateToUser(String userId) {
        actor.tell(() -> {
            RoomStateMessage msg = buildRoomStateMessage();
            broadcastService.sendToUser(userId, "/queue/room-state", msg);
        });
    }

    public void fillRoomCreatedMessage(RoomCreatedMessage msg) {
        actor.ask(() -> {
            RoomStateMessage state = buildRoomStateMessage();
            msg.setHostId(state.getHostId());
            msg.setPlayers(state.getPlayers());
            msg.setCanStart(state.isCanStart());
            msg.setMaxPlayers(state.getMaxPlayers());
            return null;
        }, null);
    }

    private RoomStateMessage buildRoomStateMessage() {
        List<RoomStateMessage.PlayerSlot> slots = new ArrayList<>();
        boolean allConnectedHumansReady = true;
        long connectedHumanCount = 0;
        int eligibleSeatCount = 0;

        for (Map.Entry<String, PlayerConnection> entry : connections.entrySet()) {
            String pid = entry.getKey();
            PlayerConnection conn = entry.getValue();
            boolean isReady = readyPlayers.contains(pid);
            boolean isHost = pid.equals(hostId);
            boolean connected = conn.isAiAgent() || isSeatConnected(pid);

            RoomStateMessage.PlayerSlot slot = new RoomStateMessage.PlayerSlot(
                    pid, isReady, conn.isAiAgent(), isHost, conn.getAgentType());
            slot.setConnected(connected);
            slots.add(slot);

            if (conn.isAiAgent()) {
                eligibleSeatCount++;
            } else if (connected) {
                connectedHumanCount++;
                eligibleSeatCount++;
                if (!isReady) {
                    allConnectedHumansReady = false;
                }
            }
        }

        boolean canStart = allConnectedHumansReady && connectedHumanCount >= 1 && eligibleSeatCount >= 2;

        return new RoomStateMessage(roomId, name, hostId, slots, canStart,
                gameConfig.getMaxPlayers());
    }

    private void broadcastSessionSummary() {
        log.info("Broadcasting session summary for room {}, {} hands played", roomId, handNumber);
        List<SessionSummaryMessage.PlayerSummary> summaries = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : playerChips.entrySet()) {
            String seatId = entry.getKey();
            int chips = entry.getValue();
            int starting = sessionStartingChips.getOrDefault(seatId, gameConfig.getStartingChips());
            summaries.add(new SessionSummaryMessage.PlayerSummary(
                    seatId, starting, chips, chips - starting, chips <= 0));
        }

        long duration = System.currentTimeMillis() - sessionStartTime;
        SessionSummaryMessage msg = new SessionSummaryMessage(roomId, handNumber, duration, summaries);
        lastSessionSummary = msg;
        broadcastService.sendToRoom(roomId, msg);
    }

    private Map<String, String> buildAgentTypeMap() {
        Map<String, String> agentTypeMap = new HashMap<>();
        for (Map.Entry<String, PlayerConnection> entry : connections.entrySet()) {
            if (entry.getValue().getAgentType() != null) {
                agentTypeMap.put(entry.getKey(), entry.getValue().getAgentType());
            }
        }
        return agentTypeMap;
    }

    private Set<String> collectDisconnectedSeats() {
        Set<String> disconnected = new HashSet<>();
        for (Map.Entry<String, PlayerConnection> entry : connections.entrySet()) {
            if (!entry.getValue().isAiAgent() && !isSeatConnected(entry.getKey())) {
                disconnected.add(entry.getKey());
            }
        }
        return disconnected;
    }

    private void broadcastGameState() {
        Map<String, String> agentTypeMap = buildAgentTypeMap();
        Set<String> disconnectedSeats = collectDisconnectedSeats();
        for (Map.Entry<String, PlayerConnection> entry : connections.entrySet()) {
            String userId = entry.getKey();
            GameStateMessage msg = GameStateProjection.toPlayerView(
                    roomId, currentGameState, userId, agentTypeMap, disconnectedSeats);
            broadcastService.sendToUser(userId, "/queue/game-state", msg);
        }
    }

    private void broadcastGameStateExcept(String excludedUserId, Map<String, String> agentTypeMap,
                                          Set<String> disconnectedSeats) {
        for (Map.Entry<String, PlayerConnection> entry : connections.entrySet()) {
            String userId = entry.getKey();
            if (userId.equals(excludedUserId)) continue;
            GameStateMessage msg = GameStateProjection.toPlayerView(
                    roomId, currentGameState, userId, agentTypeMap, disconnectedSeats);
            broadcastService.sendToUser(userId, "/queue/game-state", msg);
        }
    }

    private void broadcastGameResult() {
        Map<String, Integer> chipChanges = getChipChanges();
        String winnerId = findWinner(chipChanges);
        GameResultMessage result = new GameResultMessage();
        result.setGameId(roomId + "_" + handNumber);
        result.setWinnerSeatId(winnerId);
        result.setPotAmount(lastPotAmount);
        result.setChipChanges(chipChanges);
        result.setAiDecisions(new ArrayList<>(aiDecisionsThisHand));
        lastGameResult = result;
        broadcastService.sendToRoom(roomId, result);
    }

    private String findWinner(Map<String, Integer> chipChanges) {
        if (chipChanges == null || chipChanges.isEmpty()) return null;
        String bestId = null;
        int bestGain = Integer.MIN_VALUE;
        for (Map.Entry<String, Integer> entry : chipChanges.entrySet()) {
            if (entry.getValue() > bestGain) {
                bestGain = entry.getValue();
                bestId = entry.getKey();
            }
        }
        return bestId;
    }

    private Map<String, Integer> getChipChanges() {
        Map<String, Integer> changes = new HashMap<>();
        for (PlayerState p : currentGameState.getPlayers()) {
            int initial = startingChipsThisHand.getOrDefault(p.getSeatId(), gameConfig.getStartingChips());
            changes.put(p.getSeatId(), p.getChips() - initial);
        }
        return changes;
    }

    private void handleCurrentPlayer() {
        if (currentGameState == null || status != RoomStatus.PLAYING) return;
        PlayerState current = currentGameState.getCurrentPlayer();
        if (current == null) return;

        final String seatId = current.getSeatId();
        final int expectedHand = handNumber;
        final long expectedTurnSeq = ++turnSequence;
        final GameState stateSnapshot = currentGameState;
        PlayerConnection conn = connections.get(seatId);

        if (conn == null) {
            // Seat already removed from room while still present in GameState — auto-fold to keep hand moving
            applyActionInternal(seatId, new FoldAction(seatId), null, true);
            return;
        }

        if (conn.isAiAgent()) {
            clearTurnDeadline();
            final BuiltinAgent agent = selectAgent(conn);
            final String requestedAgentType = conn.getAgentType() != null ? conn.getAgentType() : "simple";
            final String scopedGameId = roomId + ":" + seatId;
            final GameState sanitizedSnapshot = GameStateSanitizer.sanitize(stateSnapshot, seatId);
            final PlayerState sanitizedSelf = sanitizedSnapshot.getPlayers().stream()
                    .filter(p -> p.getSeatId().equals(seatId))
                    .findFirst().orElse(current);
            pendingTurnTask = turnScheduler.schedule(() -> {
                try {
                    aiExecutor.submit(() -> {
                        long startNanos = System.nanoTime();
                        AgentDecision decision = null;
                        Action chosenAction = null;
                        boolean fallback = false;
                        try {
                            decision = agent.decideWithMeta(scopedGameId, sanitizedSnapshot, sanitizedSelf);
                            chosenAction = decision != null ? decision.getAction() : null;
                        } catch (Exception e) {
                            fallback = true;
                            log.warn("AI agent {} failed in room {} hand {}: {}",
                                    seatId, roomId, expectedHand, e.getMessage());
                        }
                        if (chosenAction == null) {
                            fallback = true;
                            chosenAction = safeFallbackAction(stateSnapshot, current);
                            decision = null;
                        } else if (decision != null && decision.getExecutionPath() != null
                                && decision.getExecutionPath().contains("fallback")) {
                            fallback = true;
                        }
                        metrics.recordAiDecision(requestedAgentType, fallback, System.nanoTime() - startNanos);
                        applyActionIfCurrent(expectedHand, expectedTurnSeq, seatId, chosenAction, decision, false);
                    });
                } catch (RejectedExecutionException e) {
                    log.warn("AI executor saturated for room {} hand {} seat {}; applying safe fallback",
                            roomId, expectedHand, seatId);
                    metrics.recordAiDecision(requestedAgentType, true, 0L);
                    applyActionIfCurrent(expectedHand, expectedTurnSeq, seatId,
                            safeFallbackAction(stateSnapshot, current), null, true);
                }
            }, AI_THINK_DELAY_MS, TimeUnit.MILLISECONDS);
        } else {
            SeatRuntimeState seatState = seatStates.computeIfAbsent(seatId, k -> new SeatRuntimeState());
            long timeoutMs = resolveTurnTimeoutMs(seatState);
            currentTurnDeadlineEpochMs = System.currentTimeMillis() + timeoutMs;
            currentTurnHandNumber = expectedHand;
            currentTurnSeatId = seatId;

            if (seatState.connected) {
                ActionRequiredMessage msg = buildActionRequiredMessage(
                        stateSnapshot, current, (int) Math.min(Integer.MAX_VALUE, timeoutMs));
                broadcastService.sendToUser(seatId, "/queue/action-required", msg);
            }

            scheduleHumanTurnTimeout(expectedHand, expectedTurnSeq, seatId, stateSnapshot, current, timeoutMs);
        }
    }

    private long resolveTurnTimeoutMs(SeatRuntimeState seatState) {
        if (!seatState.connected) {
            if (seatState.disconnectedGraceTurnPending) {
                seatState.disconnectedGraceTurnPending = false;
                seatState.shortenedTurnTimeout = true;
                return timeoutConfig.humanTurnTimeoutMs();
            }
            seatState.shortenedTurnTimeout = true;
            return timeoutConfig.disconnectedTurnTimeoutMs();
        }
        return seatState.shortenedTurnTimeout
                ? timeoutConfig.disconnectedTurnTimeoutMs()
                : timeoutConfig.humanTurnTimeoutMs();
    }

    private void rearmHumanTurnWithRemainingTime(int expectedHand, String seatId) {
        if (currentGameState == null || status != RoomStatus.PLAYING) return;
        PlayerState current = currentGameState.getCurrentPlayer();
        if (current == null || !current.getSeatId().equals(seatId)) return;

        if (currentTurnHandNumber != expectedHand || !seatId.equals(currentTurnSeatId) || currentTurnDeadlineEpochMs <= 0L) {
            handleCurrentPlayer();
            return;
        }

        long remainingMs = currentTurnDeadlineEpochMs - System.currentTimeMillis();
        long expectedTurnSeq = ++turnSequence;
        if (remainingMs <= 0L) {
            executeHumanTurnTimeout(expectedHand, expectedTurnSeq, seatId, currentGameState, current);
            return;
        }
        scheduleHumanTurnTimeout(expectedHand, expectedTurnSeq, seatId, currentGameState, current, remainingMs);
    }

    private void scheduleHumanTurnTimeout(int expectedHand, long expectedTurnSeq, String seatId,
                                          GameState stateSnapshot, PlayerState current, long delayMs) {
        pendingTurnTask = turnScheduler.schedule(() ->
                actor.tell(() -> executeHumanTurnTimeout(expectedHand, expectedTurnSeq, seatId, stateSnapshot, current)),
                Math.max(0L, delayMs), TimeUnit.MILLISECONDS);
    }

    private void executeHumanTurnTimeout(int expectedHand, long expectedTurnSeq, String seatId,
                                         GameState stateSnapshot, PlayerState current) {
        if (status != RoomStatus.PLAYING || currentGameState == null
                || handNumber != expectedHand || turnSequence != expectedTurnSeq) {
            return;
        }
        PlayerState liveCurrent = currentGameState.getCurrentPlayer();
        if (liveCurrent == null || !liveCurrent.getSeatId().equals(seatId)) {
            return;
        }
        SeatRuntimeState seatState = seatStates.get(seatId);
        if (seatState != null) {
            // Both online AFK timeout and disconnected timeout shorten subsequent turns to 10s
            seatState.shortenedTurnTimeout = true;
            seatState.disconnectedGraceTurnPending = false;
        }
        Action fallbackAction = safeFallbackAction(currentGameState, liveCurrent);
        metrics.recordTurnTimeout();
        log.info("Room {} hand {} player {} timed out; applying {}",
                roomId, expectedHand, seatId, fallbackAction.getType());
        applyActionInternal(seatId, fallbackAction, null, true);
    }

    private ActionRequiredMessage buildActionRequiredMessage(GameState state, PlayerState current, int timeLimitMs) {
        ActionRequiredMessage msg = new ActionRequiredMessage();
        msg.setGameId(roomId + "_" + handNumber);
        msg.setSeatId(current.getSeatId());
        msg.setTimeLimitMs(Math.max(0, timeLimitMs));

        int currentBet = state.getCurrentBet();
        int toCall = Math.max(0, currentBet - current.getRoundContribution());
        int chips = current.getChips();
        int maxTarget = current.getRoundContribution() + chips;
        List<String> validActions = new ArrayList<>();
        validActions.add("FOLD");
        if (toCall == 0) {
            validActions.add("CHECK");
        } else if (chips > 0) {
            validActions.add("CALL");
        }
        int minAmount = 0;
        int maxAmount = maxTarget;
        if (currentBet == 0 && chips > 0) {
            validActions.add("BET");
            minAmount = Math.min(Math.max(1, state.getBigBlind()), maxTarget);
        } else if (currentBet > 0 && chips > toCall && maxTarget > currentBet) {
            validActions.add("RAISE");
            int minIncrement = Math.max(1, state.getMinRaiseIncrement());
            minAmount = Math.min(currentBet + minIncrement, maxTarget);
        }
        if (chips > 0) {
            validActions.add("ALL_IN");
        }
        msg.setValidActions(validActions);
        msg.setMinAmount(minAmount);
        msg.setMaxAmount(maxAmount);
        return msg;
    }

    private Action safeFallbackAction(GameState state, PlayerState actor) {
        return (actor.getRoundContribution() == state.getCurrentBet())
                ? new CheckAction(actor.getSeatId())
                : new FoldAction(actor.getSeatId());
    }

    private void applyActionIfCurrent(int expectedHand, long expectedTurnSeq, String expectedSeatId,
                                      Action action, AgentDecision aiDecision, boolean isTimeoutOrFallback) {
        actor.tell(() -> applyActionIfCurrentInternal(
                expectedHand, expectedTurnSeq, expectedSeatId, action, aiDecision, isTimeoutOrFallback));
    }

    private boolean applyActionIfCurrentInternal(int expectedHand, long expectedTurnSeq, String expectedSeatId,
                                                 Action action, AgentDecision aiDecision, boolean isTimeoutOrFallback) {
        if (status != RoomStatus.PLAYING || currentGameState == null
                || handNumber != expectedHand || turnSequence != expectedTurnSeq) {
            return false;
        }
        PlayerState current = currentGameState.getCurrentPlayer();
        if (current == null || !current.getSeatId().equals(expectedSeatId)) {
            return false;
        }
        applyActionInternal(expectedSeatId, action, aiDecision, isTimeoutOrFallback);
        return true;
    }

    private boolean isSeatConnected(String userId) {
        SeatRuntimeState state = seatStates.get(userId);
        return state == null || state.connected;
    }

    private String findNextConnectedHuman(String excludedUserId) {
        for (Map.Entry<String, PlayerConnection> entry : connections.entrySet()) {
            String pid = entry.getKey();
            if (!pid.equals(excludedUserId) && !entry.getValue().isAiAgent() && isSeatConnected(pid)) {
                return pid;
            }
        }
        return null;
    }

    private void clearTurnDeadline() {
        currentTurnDeadlineEpochMs = 0L;
        currentTurnHandNumber = -1;
        currentTurnSeatId = null;
    }

    private void cancelAllGraceTasks() {
        for (SeatRuntimeState seatState : seatStates.values()) {
            seatState.cancelGraceTask();
        }
    }

    private void scheduleSessionEnded(String finishedSessionId) {
        if (replayRecorder == null || finishedSessionId == null) {
            return;
        }
        try {
            lastIoTask = lastIoTask.thenRunAsync(() -> {
                try {
                    replayRecorder.onSessionEnded(finishedSessionId);
                } catch (Exception e) {
                    log.warn("Failed to finalize replay session {}: {}", finishedSessionId, e.getMessage());
                }
            }, ioExecutor);
        } catch (RejectedExecutionException e) {
            log.warn("Failed to schedule replay session end {}: {}", finishedSessionId, e.getMessage());
        }
    }

    private void cancelPendingTurnTask() {
        if (pendingTurnTask != null) {
            pendingTurnTask.cancel(false);
            pendingTurnTask = null;
        }
    }

    private BuiltinAgent selectAgent(PlayerConnection conn) {
        return agentRegistry.getOrDefault(conn.getAgentType());
    }

    public void close() {
        actor.ask(() -> {
            if (status == RoomStatus.CLOSED) {
                return null;
            }
            turnSequence++;
            cancelPendingTurnTask();
            clearTurnDeadline();
            cancelAllGraceTasks();
            scheduleSessionEnded(sessionId);
            sessionId = null;
            connections.clear();
            seatStates.clear();
            playerCountSnapshot = 0;
            status = RoomStatus.CLOSED;
            return null;
        }, null);
        actor.stop();
    }

    public String getRoomId() { return roomId; }
    public String getName() { return name; }
    public GameConfig getGameConfig() { return gameConfig; }
    public RoomStatus getStatus() { return status; }
    public String getHostId() { return actor.ask(() -> hostId, null); }
    public int getPlayerCount() { return playerCountSnapshot; }
    public Set<String> getPlayerIds() { return actor.ask(() -> new LinkedHashSet<>(connections.keySet()), Collections.emptySet()); }
    public boolean isPlayerConnected(String userId) {
        return actor.ask(() -> connections.containsKey(userId) && isSeatConnected(userId), false);
    }
    boolean isActorAlive() { return actor.isAlive(); }
    void awaitIdle() { actor.ask(() -> null, null); }
    long getCurrentTurnDeadlineEpochMs() { return actor.ask(() -> currentTurnDeadlineEpochMs, 0L); }
    int getHandNumber() { return actor.ask(() -> handNumber, 0); }
    GameState getCurrentGameStateSnapshot() { return actor.ask(() -> currentGameState, null); }
}
