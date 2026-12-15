package com.texasholdem.server.metrics;

import com.texasholdem.server.config.BoundedVirtualThreadExecutor;
import com.texasholdem.server.room.RoomManager;
import com.texasholdem.server.session.AuthService;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutorService;

/**
 * Binds runtime gauges (active rooms, online sessions, bounded virtual-thread permits)
 * to {@link PokerMetrics} once Spring beans are initialized.
 */
@Component
public class PokerMetricsBinder {
    private final PokerMetrics metrics;
    private final RoomManager roomManager;
    private final AuthService authService;
    private final ExecutorService aiExecutor;
    private final ExecutorService ioExecutor;

    public PokerMetricsBinder(PokerMetrics metrics,
                              RoomManager roomManager,
                              AuthService authService,
                              @Qualifier("aiExecutor") ExecutorService aiExecutor,
                              @Qualifier("ioExecutor") ExecutorService ioExecutor) {
        this.metrics = metrics;
        this.roomManager = roomManager;
        this.authService = authService;
        this.aiExecutor = aiExecutor;
        this.ioExecutor = ioExecutor;
    }

    @PostConstruct
    public void bindGauges() {
        metrics.registerActiveRoomsGauge(roomManager, RoomManager::getActiveRoomCount);
        metrics.registerOnlineSessionsGauge(authService, AuthService::getOnlineUserCount);
        if (aiExecutor instanceof BoundedVirtualThreadExecutor boundedAi) {
            metrics.registerVirtualThreadExecutor("ai", boundedAi);
        }
        if (ioExecutor instanceof BoundedVirtualThreadExecutor boundedIo) {
            metrics.registerVirtualThreadExecutor("io", boundedIo);
        }
    }
}
