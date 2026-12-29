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
    private static final long HUMAN_TURN_TIMEOUT_MS = 30000L;
    private static final long AI_THINK_DELAY_MS = 500L;

    private final String roomId;
    private final String name;
    private final GameConfig gameConfig;
    private final RoomModePolicy modePolicy;
    private final RoomChipLedger chipLedger = new RoomChipLedger();
    private final VirtualThreadRoomActor actor;
    private final Map<String, PlayerConnection> connections = new LinkedHashMap<>();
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
    private final PokerMetrics metrics;

    private GameState currentGameState;
    private volatile RoomStatus status = RoomStatus.WAITING;
    private volatile int playerCountSnapshot = 0;
    private String lastDealerSeatId;
    private int lastDealerPhysicalIndex = 0;
    private int handNumber = 0;
    private long sessionStartTime;
    private String sessionId;
    private String hostId;
    private Map<String, Integer> startingChipsThisHand = new LinkedHashMap<>();
    private final List<GameResultMessage.AiDecisionView> aiDecisionsThisHand = new ArrayList<>();
    private int lastPotAmount = 0;
    private long turnSequence = 0;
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
        this(roomId, name, gameConfig, RoomModePolicyFactory.create(RoomMode.TOURNAMENT),
                broadcastService, replayRecorder, statsService,
                agentRegistry, aiExecutor, ioExecutor, turnScheduler, onRoomClosed, metrics);
    }

    public GameRoom(String roomId, String name, GameConfig gameConfig,
                    RoomModePolicy modePolicy,
                    BroadcastService broadcastService, ReplayRecorder replayRecorder,
                    PlayerStatsService statsService,
                    AgentRegistry agentRegistry,
                    ExecutorService aiExecutor, ExecutorService ioExecutor,
                    ScheduledExecutorService turnScheduler,
                    Consumer<String> onRoomClosed,
                    PokerMetrics metrics) {
        this.roomId = roomId;
        this.name = name;
        this.gameConfig = gameConfig;
        this.modePolicy = modePolicy != null ? modePolicy : RoomModePolicyFactory.create(RoomMode.TOURNAMENT);
        this.actor = new VirtualThreadRoomActor(roomId);
        this.broadcastService = broadcastService;
        this.replayRecorder = replayRecorder;
        this.statsService = statsService;
        this.agentRegistry = agentRegistry;
        this.aiExecutor = aiExecutor;
        this.ioExecutor = ioExecutor;
        this.turnScheduler = turnScheduler;
        this.onRoomClosed = onRoomClosed;
        this.metrics = metrics != null ? metrics : PokerMetrics.noop();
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
            chipLedger.registerSeat(connection.getUserId(), gameConfig.getStartingChips());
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

    private record RemovalOutcome(boolean removed, boolean closed, String closedSessionId,
                                  CompletableFuture<Void> priorIoTask) {}

    public boolean removePlayer(String userId) {
        RemovalOutcome outcome = actor.ask(() -> {
            if (!connections.containsKey(userId)) {
                return new RemovalOutcome(false, false, null, null);
            }

            // If a player leaves mid-hand while it is their turn, fold them first so the hand does not stall
            if (status == RoomStatus.PLAYING && currentGameState != null) {
                PlayerState current = currentGameState.getCurrentPlayer();
                if (current != null && current.getSeatId().equals(userId)) {
                    applyActionInternal(userId, new FoldAction(userId));
                }
            }

            connections.remove(userId);
            readyPlayers.remove(userId);
            if (handNumber > 0) {
                chipLedger.recordDeparture(userId);
            } else {
                chipLedger.removePreSessionSeat(userId);
            }

            if (userId.equals(hostId)) {
                hostId = connections.entrySet().stream()
                        .filter(e -> !e.getValue().isAiAgent())
                        .map(Map.Entry::getKey)
                        .findFirst()
                        .orElse(null);
            }

            boolean closed = false;
            String closedSessionId = null;
            CompletableFuture<Void> priorIoTask = null;
            long humanCount = connections.values().stream().filter(c -> !c.isAiAgent()).count();
            if (humanCount == 0) {
                cancelPendingTurnTask();
                connections.clear();
                status = RoomStatus.CLOSED;
                closed = true;
                closedSessionId = sessionId;
                priorIoTask = lastIoTask;
            }
            playerCountSnapshot = connections.size();

            broadcastRoomState();
            return new RemovalOutcome(true, closed, closedSessionId, priorIoTask);
        }, new RemovalOutcome(false, false, null, null));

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
        return outcome.removed();
    }

    public void setReady(String userId, boolean ready) {
        actor.tell(() -> {
            if (status != RoomStatus.WAITING && status != RoomStatus.GAME_OVER) return;
            if (!connections.containsKey(userId)) return;
            if (connections.get(userId).isAiAgent()) return;
            if (status == RoomStatus.WAITING && chipLedger.isEliminated(userId)) return;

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
            chipLedger.registerSeat(botId, gameConfig.getStartingChips());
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
            readyPlayers.remove(botId);
            if (handNumber > 0) {
                chipLedger.recordDeparture(botId);
            } else {
                chipLedger.removePreSessionSeat(botId);
            }
            playerCountSnapshot = connections.size();

            broadcastRoomState();
            return true;
        }, false);
    }

    public void startNewHand(String requestedBy) {
        actor.tell(() -> {
            if (!requestedBy.equals(hostId)) return;
            if (status == RoomStatus.CLOSED || status == RoomStatus.PLAYING) return;
            if (connections.size() < 2) return;

            if (status == RoomStatus.GAME_OVER) {
                for (Map.Entry<String, PlayerConnection> entry : connections.entrySet()) {
                    if (!entry.getValue().isAiAgent() && !readyPlayers.contains(entry.getKey())) {
                        return;
                    }
                }
                scheduleSessionEnded(sessionId);
                sessionId = null;
                status = RoomStatus.WAITING;
                handNumber = 0;
                lastDealerSeatId = null;
                lastDealerPhysicalIndex = 0;
                chipLedger.resetForNewSession(connections.keySet(), gameConfig.getStartingChips());
                for (Map.Entry<String, PlayerConnection> entry : connections.entrySet()) {
                    if (entry.getValue().isAiAgent() || entry.getKey().equals(hostId)) {
                        readyPlayers.add(entry.getKey());
                    }
                }
            }

            List<String> eligibleSeatIds = selectEligibleSeatIds();
            if (eligibleSeatIds.size() < 2) return;

            for (String seatId : eligibleSeatIds) {
                PlayerConnection conn = connections.get(seatId);
                if (conn != null && !conn.isAiAgent() && !readyPlayers.contains(seatId)) {
                    return;
                }
            }

            handNumber++;
            if (handNumber == 1) {
                sessionId = roomId + "_" + System.currentTimeMillis();
                sessionStartTime = System.currentTimeMillis();
                chipLedger.ensureSessionInitialized(connections.keySet(), gameConfig.getStartingChips());
            }

            int dealerIndexInActive = selectDealerIndexAndAdvance(eligibleSeatIds);

            List<PlayerState> seats = new ArrayList<>();
            startingChipsThisHand.clear();
            for (String userId : eligibleSeatIds) {
                int chips = chipLedger.getChips(userId, gameConfig.getStartingChips());
                startingChipsThisHand.put(userId, chips);
                seats.add(new PlayerState(userId, chips));
            }
            chipLedger.recordHandStartChips(startingChipsThisHand);

            lastPotAmount = 0;
            aiDecisionsThisHand.clear();
            long seed = System.nanoTime();
            currentGameState = engine.startNewHand(gameConfig, seats, dealerIndexInActive, seed, handNumber);
            status = RoomStatus.PLAYING;
            metrics.recordHandStarted();

            if (replayRecorder != null) {
                replayRecorder.onHandStarted(sessionId, roomId, handNumber, currentGameState,
                        new LinkedHashMap<>(connections), new LinkedHashMap<>(startingChipsThisHand),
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
        actor.tell(() -> applyActionInternal(userId, action));
    }

    private void applyActionInternal(String userId, Action action) {
        applyActionInternal(userId, action, null);
    }

    private void applyActionInternal(String userId, Action action, AgentDecision aiDecision) {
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
                // Re-arm turn timeout for the human player after an invalid action
                handleCurrentPlayer();
                return;
            }
        }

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
        status = RoomStatus.WAITING;
        metrics.recordHandSettled();

        final GameState settledSnapshot = currentGameState;
        final String handSessionId = sessionId;
        final int settledHandNumber = handNumber;
        final int settledPot = lastPotAmount;
        final Map<String, Integer> finalChips = new HashMap<>();
        final Map<String, Integer> startingSnapshot = new HashMap<>(startingChipsThisHand);
        final Map<String, PlayerConnection> connectionsSnapshot = new LinkedHashMap<>(connections);

        chipLedger.syncAfterHand(settledSnapshot);
        for (PlayerState p : settledSnapshot.getPlayers()) {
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

        RoomModePolicy.SettlementDecision decision = modePolicy.evaluateAfterHand(
                settledSnapshot, chipLedger, connections);
        for (String eliminatedId : decision.newlyEliminatedSeatIds()) {
            readyPlayers.remove(eliminatedId);
            log.info("Player {} eliminated in room {} (mode={})", eliminatedId, roomId, modePolicy.getModeId());
        }

        if (decision.gameOver()) {
            status = RoomStatus.GAME_OVER;
            if (hostId != null && connections.containsKey(hostId)) {
                readyPlayers.add(hostId);
            }
            for (Map.Entry<String, PlayerConnection> entry : connections.entrySet()) {
                if (entry.getValue().isAiAgent()) {
                    readyPlayers.add(entry.getKey());
                }
            }
            broadcastSessionSummary();
        }

        broadcastRoomState();
    }

    private List<String> selectEligibleSeatIds() {
        List<String> eligible = new ArrayList<>();
        for (Map.Entry<String, PlayerConnection> entry : connections.entrySet()) {
            String seatId = entry.getKey();
            if (modePolicy.isSeatEligibleForHand(seatId, chipLedger, entry.getValue())) {
                eligible.add(seatId);
            }
        }
        return eligible;
    }

    private int selectDealerIndexAndAdvance(List<String> eligibleSeatIds) {
        List<String> physicalSeats = new ArrayList<>(connections.keySet());
        String chosenDealerId;
        if (lastDealerSeatId == null) {
            chosenDealerId = eligibleSeatIds.get(0);
        } else {
            Set<String> eligibleSet = new HashSet<>(eligibleSeatIds);
            int physicalSize = physicalSeats.size();
            int lastIdx = physicalSeats.indexOf(lastDealerSeatId);
            int startIdx = (lastIdx >= 0)
                    ? (lastIdx + 1) % physicalSize
                    : Math.floorMod(lastDealerPhysicalIndex, physicalSize);
            chosenDealerId = eligibleSeatIds.get(0);
            for (int offset = 0; offset < physicalSize; offset++) {
                String candidate = physicalSeats.get((startIdx + offset) % physicalSize);
                if (eligibleSet.contains(candidate)) {
                    chosenDealerId = candidate;
                    break;
                }
            }
        }
        lastDealerSeatId = chosenDealerId;
        lastDealerPhysicalIndex = physicalSeats.indexOf(chosenDealerId);
        return eligibleSeatIds.indexOf(chosenDealerId);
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
            msg.setGameMode(state.getGameMode());
            return null;
        }, null);
    }

    private RoomStateMessage buildRoomStateMessage() {
        List<RoomStateMessage.PlayerSlot> slots = new ArrayList<>();
        for (Map.Entry<String, PlayerConnection> entry : connections.entrySet()) {
            String pid = entry.getKey();
            PlayerConnection conn = entry.getValue();
            boolean isReady = readyPlayers.contains(pid);
            boolean isHost = pid.equals(hostId);
            RoomStateMessage.PlayerSlot slot = new RoomStateMessage.PlayerSlot(
                    pid, isReady, conn.isAiAgent(), isHost, conn.getAgentType());
            slot.setChips(chipLedger.getChips(pid, gameConfig.getStartingChips()));
            slot.setEliminated(chipLedger.isEliminated(pid));
            slots.add(slot);
        }

        boolean allReady = true;
        int startableSeatCount;
        if (status == RoomStatus.GAME_OVER) {
            startableSeatCount = connections.size();
            for (Map.Entry<String, PlayerConnection> entry : connections.entrySet()) {
                if (!entry.getValue().isAiAgent() && !readyPlayers.contains(entry.getKey())) {
                    allReady = false;
                    break;
                }
            }
        } else {
            List<String> eligibleSeatIds = selectEligibleSeatIds();
            startableSeatCount = eligibleSeatIds.size();
            for (String seatId : eligibleSeatIds) {
                PlayerConnection conn = connections.get(seatId);
                if (conn != null && !conn.isAiAgent() && !readyPlayers.contains(seatId)) {
                    allReady = false;
                    break;
                }
            }
        }
        long humanCount = connections.values().stream().filter(c -> !c.isAiAgent()).count();
        boolean canStart = allReady && humanCount >= 1 && startableSeatCount >= 2;

        RoomStateMessage msg = new RoomStateMessage(roomId, name, hostId, slots, canStart,
                gameConfig.getMaxPlayers());
        msg.setGameMode(modePolicy.getModeId());
        return msg;
    }

    private void broadcastSessionSummary() {
        log.info("Broadcasting session summary for room {}, {} hands played (mode={}, zeroSum={})",
                roomId, handNumber, modePolicy.getModeId(), chipLedger.verifyGlobalZeroSum());
        List<SessionSummaryMessage.PlayerSummary> summaries = modePolicy.buildSessionSummary(chipLedger);

        long duration = System.currentTimeMillis() - sessionStartTime;
        SessionSummaryMessage msg = new SessionSummaryMessage(roomId, handNumber, duration, summaries);
        broadcastService.sendToRoom(roomId, msg);
    }

    private void broadcastGameState() {
        Map<String, String> agentTypeMap = new HashMap<>();
        for (Map.Entry<String, PlayerConnection> entry : connections.entrySet()) {
            if (entry.getValue().getAgentType() != null) {
                agentTypeMap.put(entry.getKey(), entry.getValue().getAgentType());
            }
        }
        for (Map.Entry<String, PlayerConnection> entry : connections.entrySet()) {
            String userId = entry.getKey();
            GameStateMessage msg = GameStateProjection.toPlayerView(roomId, currentGameState, userId, agentTypeMap);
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
            // Disconnected seat still present in GameState — auto-fold to keep hand moving
            applyActionInternal(seatId, new FoldAction(seatId));
            return;
        }

        if (conn.isAiAgent()) {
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
                        applyActionIfCurrent(expectedHand, expectedTurnSeq, seatId, chosenAction, decision);
                    });
                } catch (RejectedExecutionException e) {
                    log.warn("AI executor saturated for room {} hand {} seat {}; applying safe fallback",
                            roomId, expectedHand, seatId);
                    metrics.recordAiDecision(requestedAgentType, true, 0L);
                    applyActionIfCurrent(expectedHand, expectedTurnSeq, seatId,
                            safeFallbackAction(stateSnapshot, current), null);
                }
            }, AI_THINK_DELAY_MS, TimeUnit.MILLISECONDS);
        } else {
            ActionRequiredMessage msg = buildActionRequiredMessage(stateSnapshot, current);
            broadcastService.sendToUser(seatId, "/queue/action-required", msg);

            pendingTurnTask = turnScheduler.schedule(() -> {
                Action fallbackAction = safeFallbackAction(stateSnapshot, current);
                actor.tell(() -> {
                    if (applyActionIfCurrentInternal(expectedHand, expectedTurnSeq, seatId, fallbackAction, null)) {
                        metrics.recordTurnTimeout();
                        log.info("Room {} hand {} player {} timed out; applying {}",
                                roomId, expectedHand, seatId, fallbackAction.getType());
                    }
                });
            }, HUMAN_TURN_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        }
    }

    private ActionRequiredMessage buildActionRequiredMessage(GameState state, PlayerState current) {
        ActionRequiredMessage msg = new ActionRequiredMessage();
        msg.setGameId(roomId + "_" + handNumber);
        msg.setSeatId(current.getSeatId());
        msg.setTimeLimitMs((int) HUMAN_TURN_TIMEOUT_MS);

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
        } else if (currentBet > 0 && chips > toCall && maxTarget > currentBet && current.canReopenRaise()) {
            validActions.add("RAISE");
            int minIncrement = Math.max(1, state.getMinRaiseIncrement());
            minAmount = Math.min(currentBet + minIncrement, maxTarget);
        }
        if (chips > 0 && (current.canReopenRaise() || maxTarget <= currentBet)) {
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
                                      Action action, AgentDecision aiDecision) {
        actor.tell(() -> applyActionIfCurrentInternal(expectedHand, expectedTurnSeq, expectedSeatId, action, aiDecision));
    }

    private boolean applyActionIfCurrentInternal(int expectedHand, long expectedTurnSeq, String expectedSeatId,
                                                 Action action, AgentDecision aiDecision) {
        if (status != RoomStatus.PLAYING || currentGameState == null
                || handNumber != expectedHand || turnSequence != expectedTurnSeq) {
            return false;
        }
        PlayerState current = currentGameState.getCurrentPlayer();
        if (current == null || !current.getSeatId().equals(expectedSeatId)) {
            return false;
        }
        applyActionInternal(expectedSeatId, action, aiDecision);
        return true;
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
            scheduleSessionEnded(sessionId);
            sessionId = null;
            connections.clear();
            playerCountSnapshot = 0;
            status = RoomStatus.CLOSED;
            return null;
        }, null);
        actor.stop();
    }

    public String getRoomId() { return roomId; }
    public String getName() { return name; }
    public GameConfig getGameConfig() { return gameConfig; }
    public RoomMode getRoomMode() { return modePolicy.getMode(); }
    public RoomStatus getStatus() { return status; }
    public String getHostId() { return actor.ask(() -> hostId, null); }
    public int getPlayerCount() { return playerCountSnapshot; }
    public Set<String> getPlayerIds() { return actor.ask(() -> new LinkedHashSet<>(connections.keySet()), Collections.emptySet()); }
    String getLastDealerSeatId() { return actor.ask(() -> lastDealerSeatId, null); }
    int getPlayerChips(String userId) { return actor.ask(() -> chipLedger.getChips(userId, 0), 0); }
    boolean isPlayerEliminated(String userId) { return actor.ask(() -> chipLedger.isEliminated(userId), false); }
    GameState getCurrentGameStateSnapshot() { return actor.ask(() -> currentGameState, null); }
    boolean isActorAlive() { return actor.isAlive(); }
    void awaitIdle() { actor.ask(() -> null, null); }
}
