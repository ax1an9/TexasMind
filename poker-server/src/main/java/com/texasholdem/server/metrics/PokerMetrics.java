package com.texasholdem.server.metrics;

import com.texasholdem.server.config.BoundedVirtualThreadExecutor;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;
import java.util.function.ToDoubleFunction;

/**
 * Centralized Micrometer metrics for {@code poker-server}.
 * Exposed via Spring Boot Actuator ({@code /actuator/metrics}, {@code /actuator/prometheus}).
 */
@Component
public class PokerMetrics {
    private final MeterRegistry registry;
    private final Counter handsStarted;
    private final Counter handsSettled;
    private final Counter turnTimeouts;
    private final Counter playersDisconnected;
    private final Counter playersReconnected;
    private final Counter playersDisconnectExpired;

    public PokerMetrics(MeterRegistry registry) {
        this.registry = registry != null ? registry : new SimpleMeterRegistry();
        this.handsStarted = Counter.builder("texasholdem.hands.started")
                .description("Total number of poker hands started")
                .register(this.registry);
        this.handsSettled = Counter.builder("texasholdem.hands.settled")
                .description("Total number of poker hands settled")
                .register(this.registry);
        this.turnTimeouts = Counter.builder("texasholdem.turns.timeout")
                .description("Total number of human player turn timeouts")
                .register(this.registry);
        this.playersDisconnected = Counter.builder("texasholdem.players.disconnected")
                .description("Total number of human player disconnects entering grace period")
                .register(this.registry);
        this.playersReconnected = Counter.builder("texasholdem.players.reconnected")
                .description("Total number of human player reconnections during grace period")
                .register(this.registry);
        this.playersDisconnectExpired = Counter.builder("texasholdem.players.disconnect_expired")
                .description("Total number of disconnected players removed after grace expiry")
                .register(this.registry);
    }

    public static PokerMetrics noop() {
        return new PokerMetrics(new SimpleMeterRegistry());
    }

    public <T> void registerActiveRoomsGauge(T stateObject, ToDoubleFunction<T> valueFunction) {
        Gauge.builder("texasholdem.rooms.active", stateObject, valueFunction)
                .description("Current number of active poker rooms")
                .register(registry);
    }

    public <T> void registerOnlineSessionsGauge(T stateObject, ToDoubleFunction<T> valueFunction) {
        Gauge.builder("texasholdem.sessions.online", stateObject, valueFunction)
                .description("Current number of online authenticated sessions")
                .register(registry);
    }

    public void registerVirtualThreadExecutor(String executorName, BoundedVirtualThreadExecutor executor) {
        if (executor == null) {
            return;
        }
        Gauge.builder("texasholdem.executor.vt.permits.available", executor,
                        BoundedVirtualThreadExecutor::getAvailablePermits)
                .tag("executor", executorName)
                .description("Available concurrency permits on bounded virtual-thread executor")
                .register(registry);
        Gauge.builder("texasholdem.executor.vt.inflight", executor,
                        BoundedVirtualThreadExecutor::getInFlightCount)
                .tag("executor", executorName)
                .description("Currently executing tasks on bounded virtual-thread executor")
                .register(registry);
    }

    public void recordHandStarted() {
        handsStarted.increment();
    }

    public void recordHandSettled() {
        handsSettled.increment();
    }

    public void recordTurnTimeout() {
        turnTimeouts.increment();
    }

    public void recordPlayerDisconnected() {
        playersDisconnected.increment();
    }

    public void recordPlayerReconnected() {
        playersReconnected.increment();
    }

    public void recordPlayerDisconnectExpired() {
        playersDisconnectExpired.increment();
    }

    public void recordAiDecision(String agentType, boolean fallback, long durationNanos) {
        String normalizedAgent = (agentType == null || agentType.isBlank()) ? "unknown" : agentType;
        Timer.builder("texasholdem.ai.decision.duration")
                .description("Time spent computing an AI agent decision")
                .tag("agent", normalizedAgent)
                .tag("fallback", Boolean.toString(fallback))
                .register(registry)
                .record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
    }

    public void recordSettlementIo(boolean success, long durationNanos) {
        Timer.builder("texasholdem.settlement.io.duration")
                .description("Time spent persisting hand replay and player stats asynchronously")
                .tag("outcome", success ? "success" : "error")
                .register(registry)
                .record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
    }

    public MeterRegistry getRegistry() {
        return registry;
    }
}
