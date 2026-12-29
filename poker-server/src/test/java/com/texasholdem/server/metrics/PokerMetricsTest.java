package com.texasholdem.server.metrics;

import com.texasholdem.ai.AgentRegistry;
import com.texasholdem.ai.SimpleHoldemAgent;
import com.texasholdem.server.config.BoundedVirtualThreadExecutor;
import com.texasholdem.server.room.RoomManager;
import com.texasholdem.server.service.BroadcastService;
import com.texasholdem.server.session.AuthService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Collections;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class PokerMetricsTest {

    @Test
    void recordsCountersAndTimers() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        PokerMetrics metrics = new PokerMetrics(registry);

        metrics.recordHandStarted();
        metrics.recordHandStarted();
        metrics.recordHandSettled();
        metrics.recordTurnTimeout();
        metrics.recordPlayerDisconnected();
        metrics.recordPlayerReconnected();
        metrics.recordPlayerDisconnectExpired();
        metrics.recordAiDecision("mccfr", false, TimeUnit.MILLISECONDS.toNanos(15));
        metrics.recordAiDecision("react", true, TimeUnit.MILLISECONDS.toNanos(120));
        metrics.recordSettlementIo(true, TimeUnit.MILLISECONDS.toNanos(8));

        Counter started = registry.find("texasholdem.hands.started").counter();
        Counter settled = registry.find("texasholdem.hands.settled").counter();
        Counter timeouts = registry.find("texasholdem.turns.timeout").counter();
        Counter disconnected = registry.find("texasholdem.players.disconnected").counter();
        Counter reconnected = registry.find("texasholdem.players.reconnected").counter();
        Counter disconnectExpired = registry.find("texasholdem.players.disconnect_expired").counter();
        Timer mccfrTimer = registry.find("texasholdem.ai.decision.duration")
                .tag("agent", "mccfr").tag("fallback", "false").timer();
        Timer fallbackTimer = registry.find("texasholdem.ai.decision.duration")
                .tag("agent", "react").tag("fallback", "true").timer();
        Timer ioTimer = registry.find("texasholdem.settlement.io.duration")
                .tag("outcome", "success").timer();

        assertNotNull(started);
        assertNotNull(settled);
        assertNotNull(timeouts);
        assertNotNull(disconnected);
        assertNotNull(reconnected);
        assertNotNull(disconnectExpired);
        assertNotNull(mccfrTimer);
        assertNotNull(fallbackTimer);
        assertNotNull(ioTimer);

        assertEquals(2.0, started.count());
        assertEquals(1.0, settled.count());
        assertEquals(1.0, timeouts.count());
        assertEquals(1.0, disconnected.count());
        assertEquals(1.0, reconnected.count());
        assertEquals(1.0, disconnectExpired.count());
        assertEquals(1L, mccfrTimer.count());
        assertEquals(1L, fallbackTimer.count());
        assertEquals(1L, ioTimer.count());
    }

    @Test
    void binderExposesLiveRoomSessionAndExecutorGauges() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        PokerMetrics metrics = new PokerMetrics(registry);
        BoundedVirtualThreadExecutor aiExec = new BoundedVirtualThreadExecutor("metrics-ai-", 4);
        BoundedVirtualThreadExecutor ioExec = new BoundedVirtualThreadExecutor("metrics-io-", 8);
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            BroadcastService broadcast = Mockito.mock(BroadcastService.class);
            AgentRegistry agentRegistry = new AgentRegistry(
                    Collections.singletonMap("simple", new SimpleHoldemAgent()), "simple");
            RoomManager roomManager = new RoomManager(broadcast, null, null, agentRegistry,
                    aiExec, ioExec, scheduler, metrics);
            AuthService authService = new AuthService();

            PokerMetricsBinder binder = new PokerMetricsBinder(metrics, roomManager, authService, aiExec, ioExec);
            binder.bindGauges();

            Gauge roomsGauge = registry.find("texasholdem.rooms.active").gauge();
            Gauge sessionsGauge = registry.find("texasholdem.sessions.online").gauge();
            Gauge aiPermitsGauge = registry.find("texasholdem.executor.vt.permits.available")
                    .tag("executor", "ai").gauge();
            Gauge ioPermitsGauge = registry.find("texasholdem.executor.vt.permits.available")
                    .tag("executor", "io").gauge();

            assertNotNull(roomsGauge);
            assertNotNull(sessionsGauge);
            assertNotNull(aiPermitsGauge);
            assertNotNull(ioPermitsGauge);

            assertEquals(0.0, roomsGauge.value());
            assertEquals(0.0, sessionsGauge.value());
            assertEquals(4.0, aiPermitsGauge.value());
            assertEquals(8.0, ioPermitsGauge.value());

            roomManager.createRoom("Table 1", 6, 10, 20, 1000);
            authService.markOnline("alice");
            assertEquals(1.0, roomsGauge.value());
            assertEquals(1.0, sessionsGauge.value());

            authService.markOffline("alice");
            assertEquals(0.0, sessionsGauge.value());

            roomManager.shutdownAllRooms();
            assertEquals(0.0, roomsGauge.value());
        } finally {
            aiExec.shutdownNow();
            ioExec.shutdownNow();
            scheduler.shutdownNow();
        }
    }
}
