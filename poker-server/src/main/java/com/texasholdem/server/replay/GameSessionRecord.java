package com.texasholdem.server.replay;

import lombok.Data;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Data
public class GameSessionRecord {
    private String sessionId;
    private String roomId;
    private String startTime;
    private String endTime;
    private List<PlayerRecord> players = new ArrayList<>();
    private List<HandRecord> hands = new ArrayList<>();
    private Map<String, Integer> finalChips = new HashMap<>();
}
