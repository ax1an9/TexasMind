package com.texasholdem.common.protocol;

import lombok.Data;

@Data
public class PlayerStatsRequest {
    private String playerId;
    private String window;
}
