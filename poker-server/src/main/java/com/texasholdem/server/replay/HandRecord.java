package com.texasholdem.server.replay;

import lombok.Data;

import java.util.List;
import java.util.Map;

@Data
public class HandRecord {
    private int handNumber;
    private String dealerSeatId;
    private int smallBlind;
    private int bigBlind;
    private Map<String, Integer> startingChips;
    private Map<String, Integer> finalChips;
    private Map<String, Integer> chipChanges;
    private Map<String, List<String>> holeCards;
    private List<String> board;
    private List<ActionRecord> actions;
    private int totalPot;
    private String winnerSeatId;
    private String winnerHandRank;
    private String startTime;
    private String endTime;
}
