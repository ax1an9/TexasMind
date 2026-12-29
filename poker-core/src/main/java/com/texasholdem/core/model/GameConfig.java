package com.texasholdem.core.model;

public final class GameConfig {
    private final int smallBlind;
    private final int bigBlind;
    private final int maxPlayers;
    private final int startingChips;
    private final int ante;

    public static final int MAX_SUPPORTED_PLAYERS = 23;
    public static final int MAX_STARTING_CHIPS = 50_000_000;

    public GameConfig(int smallBlind, int bigBlind, int maxPlayers, int startingChips) {
        this(smallBlind, bigBlind, maxPlayers, startingChips, 0);
    }

    public GameConfig(int smallBlind, int bigBlind, int maxPlayers, int startingChips, int ante) {
        if (smallBlind <= 0 || bigBlind <= 0 || smallBlind > bigBlind
                || maxPlayers < 2 || maxPlayers > MAX_SUPPORTED_PLAYERS
                || startingChips <= 0 || startingChips > MAX_STARTING_CHIPS
                || ante < 0) {
            throw new IllegalArgumentException("Invalid game config");
        }
        this.smallBlind = smallBlind;
        this.bigBlind = bigBlind;
        this.maxPlayers = maxPlayers;
        this.startingChips = startingChips;
        this.ante = ante;
    }

    public int getSmallBlind() {
        return smallBlind;
    }

    public int getBigBlind() {
        return bigBlind;
    }

    public int getMaxPlayers() {
        return maxPlayers;
    }

    public int getStartingChips() {
        return startingChips;
    }

    public int getAnte() {
        return ante;
    }
}