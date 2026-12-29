package com.texasholdem.server.replay;

import lombok.Data;

@Data
public class PlayerRecord {
    private String seatId;
    private String playerName;
    private boolean aiAgent;
}
