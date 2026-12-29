package com.texasholdem.server.room;

import com.texasholdem.common.protocol.RoomMode;

public final class RoomModePolicyFactory {
    private RoomModePolicyFactory() {
    }

    public static RoomModePolicy create(RoomMode mode) {
        if (mode == RoomMode.CLASSIC) {
            return new ClassicModePolicy();
        }
        return new TournamentModePolicy();
    }

    public static RoomModePolicy fromString(String modeName) {
        return create(RoomMode.fromString(modeName));
    }
}
