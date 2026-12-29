package com.texasholdem.server.config;

/**
 * Immutable timeout and disconnect grace configuration for {@code GameRoom}.
 */
public record RoomTimeoutConfig(
        long disconnectGraceMs,
        long humanTurnTimeoutMs,
        long disconnectedTurnTimeoutMs
) {
    public static final long DEFAULT_DISCONNECT_GRACE_MS = 120_000L;
    public static final long DEFAULT_HUMAN_TURN_TIMEOUT_MS = 30_000L;
    public static final long DEFAULT_DISCONNECTED_TURN_TIMEOUT_MS = 10_000L;

    public RoomTimeoutConfig {
        if (disconnectGraceMs <= 0) {
            throw new IllegalArgumentException("disconnectGraceMs must be > 0");
        }
        if (humanTurnTimeoutMs <= 0) {
            throw new IllegalArgumentException("humanTurnTimeoutMs must be > 0");
        }
        if (disconnectedTurnTimeoutMs <= 0) {
            throw new IllegalArgumentException("disconnectedTurnTimeoutMs must be > 0");
        }
    }

    public static RoomTimeoutConfig defaults() {
        return new RoomTimeoutConfig(
                DEFAULT_DISCONNECT_GRACE_MS,
                DEFAULT_HUMAN_TURN_TIMEOUT_MS,
                DEFAULT_DISCONNECTED_TURN_TIMEOUT_MS);
    }
}
