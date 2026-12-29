package com.texasholdem.server.room;

import com.texasholdem.ai.AgentRegistry;
import com.texasholdem.common.protocol.RoomInfo;
import com.texasholdem.common.protocol.RoomListMessage;
import com.texasholdem.common.protocol.RoomMode;
import com.texasholdem.core.model.GameConfig;
import com.texasholdem.server.config.RoomTimeoutConfig;
import com.texasholdem.server.metrics.PokerMetrics;
import com.texasholdem.server.replay.ReplayRecorder;
import com.texasholdem.server.service.BroadcastService;
import com.texasholdem.server.stats.PlayerStatsService;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

@Component
public class RoomManager {
    private final Map<String, GameRoom> rooms = new ConcurrentHashMap<>();
    private final Map<String, String> userRoomMap = new ConcurrentHashMap<>();
    private final AtomicInteger roomCounter = new AtomicInteger(0);
    private final BroadcastService broadcastService;
    private final ReplayRecorder replayRecorder;
    private final PlayerStatsService statsService;
    private final AgentRegistry agentRegistry;
    private final ExecutorService aiExecutor;
    private final ExecutorService ioExecutor;
    private final ScheduledExecutorService turnScheduler;
    private final PokerMetrics metrics;
    private final RoomTimeoutConfig timeoutConfig;

    public RoomManager(BroadcastService broadcastService, ReplayRecorder replayRecorder,
                       PlayerStatsService statsService,
                       AgentRegistry agentRegistry,
                       @Qualifier("aiExecutor") ExecutorService aiExecutor,
                       @Qualifier("ioExecutor") ExecutorService ioExecutor,
                       @Qualifier("turnScheduler") ScheduledExecutorService turnScheduler) {
        this(broadcastService, replayRecorder, statsService, agentRegistry,
                aiExecutor, ioExecutor, turnScheduler, PokerMetrics.noop(), RoomTimeoutConfig.defaults());
    }

    public RoomManager(BroadcastService broadcastService, ReplayRecorder replayRecorder,
                       PlayerStatsService statsService,
                       AgentRegistry agentRegistry,
                       @Qualifier("aiExecutor") ExecutorService aiExecutor,
                       @Qualifier("ioExecutor") ExecutorService ioExecutor,
                       @Qualifier("turnScheduler") ScheduledExecutorService turnScheduler,
                       PokerMetrics metrics) {
        this(broadcastService, replayRecorder, statsService, agentRegistry,
                aiExecutor, ioExecutor, turnScheduler, metrics, RoomTimeoutConfig.defaults());
    }

    @Autowired
    public RoomManager(BroadcastService broadcastService, ReplayRecorder replayRecorder,
                       PlayerStatsService statsService,
                       AgentRegistry agentRegistry,
                       @Qualifier("aiExecutor") ExecutorService aiExecutor,
                       @Qualifier("ioExecutor") ExecutorService ioExecutor,
                       @Qualifier("turnScheduler") ScheduledExecutorService turnScheduler,
                       PokerMetrics metrics,
                       RoomTimeoutConfig timeoutConfig) {
        this.broadcastService = broadcastService;
        this.replayRecorder = replayRecorder;
        this.statsService = statsService;
        this.agentRegistry = agentRegistry;
        this.aiExecutor = aiExecutor;
        this.ioExecutor = ioExecutor;
        this.turnScheduler = turnScheduler;
        this.metrics = metrics != null ? metrics : PokerMetrics.noop();
        this.timeoutConfig = timeoutConfig != null ? timeoutConfig : RoomTimeoutConfig.defaults();
    }

    public GameRoom createRoom(String name, int maxPlayers, int smallBlind, int bigBlind, int startingChips) {
        return createRoom(name, maxPlayers, smallBlind, bigBlind, startingChips, RoomMode.TOURNAMENT, 0);
    }

    public GameRoom createRoom(String name, int maxPlayers, int smallBlind, int bigBlind,
                               int startingChips, RoomMode mode, int ante) {
        String roomId = "room_" + roomCounter.incrementAndGet();
        GameConfig config = new GameConfig(smallBlind, bigBlind, maxPlayers, startingChips, ante);
        RoomModePolicy policy = RoomModePolicyFactory.create(mode);
        GameRoom room = new GameRoom(roomId, name, config, policy, broadcastService, replayRecorder,
                statsService, agentRegistry, aiExecutor, ioExecutor, turnScheduler,
                this::removeRoom, metrics, timeoutConfig,
                expiredUserId -> {
                    unregisterUserRoom(expiredUserId, roomId);
                    broadcastService.sendToLobby(new RoomListMessage(listRooms()));
                });
        rooms.put(roomId, room);
        return room;
    }

    public GameRoom getRoom(String roomId) {
        return rooms.get(roomId);
    }

    public void registerUserRoom(String userId, String roomId) {
        if (userId != null && roomId != null) {
            userRoomMap.put(userId, roomId);
        }
    }

    public void unregisterUserRoom(String userId, String roomId) {
        if (userId != null) {
            userRoomMap.remove(userId, roomId);
        }
    }

    public String getUserRoomId(String userId) {
        return userId != null ? userRoomMap.get(userId) : null;
    }

    public List<RoomInfo> listRooms() {
        List<RoomInfo> list = new ArrayList<>();
        for (GameRoom room : rooms.values()) {
            if (room.getStatus() == RoomStatus.CLOSED) {
                continue;
            }
            list.add(new RoomInfo(room.getRoomId(), room.getName(),
                    room.getPlayerCount(), room.getGameConfig().getMaxPlayers(),
                    room.getStatus().name()));
        }
        return list;
    }

    public int getActiveRoomCount() {
        int count = 0;
        for (GameRoom room : rooms.values()) {
            if (room.getStatus() != RoomStatus.CLOSED) {
                count++;
            }
        }
        return count;
    }

    public void removeRoom(String roomId) {
        GameRoom removed = rooms.remove(roomId);
        if (removed != null) {
            userRoomMap.entrySet().removeIf(e -> roomId.equals(e.getValue()));
            removed.close();
        }
    }

    @PreDestroy
    public void shutdownAllRooms() {
        for (String roomId : new ArrayList<>(rooms.keySet())) {
            removeRoom(roomId);
        }
        userRoomMap.clear();
    }
}
