package com.texasholdem.common.protocol;

public enum RoomMode {
    TOURNAMENT,
    CLASSIC;

    public static RoomMode fromString(String value) {
        if (value == null || value.trim().isEmpty()) {
            return TOURNAMENT;
        }
        String trimmed = value.trim();
        for (RoomMode mode : values()) {
            if (mode.name().equalsIgnoreCase(trimmed)) {
                return mode;
            }
        }
        return TOURNAMENT;
    }
}
