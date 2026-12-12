package com.texasholdem.ai.arena;

/**
 * Configuration for a headless {@link AgentArena} experiment against {@code poker-core}.
 */
public final class ArenaConfig {
    private final int hands;
    private final int smallBlind;
    private final int bigBlind;
    private final int startingChips;
    private final long seed;
    private final boolean duplicateDeals;
    private final boolean resetStacksEachHand;
    private final int traceSampleCount;

    private ArenaConfig(Builder b) {
        this.hands = b.hands;
        this.smallBlind = b.smallBlind;
        this.bigBlind = b.bigBlind;
        this.startingChips = b.startingChips;
        this.seed = b.seed;
        this.duplicateDeals = b.duplicateDeals;
        this.resetStacksEachHand = b.resetStacksEachHand;
        this.traceSampleCount = b.traceSampleCount;
    }

    public static Builder builder() {
        return new Builder();
    }

    public int getHands() { return hands; }
    public int getSmallBlind() { return smallBlind; }
    public int getBigBlind() { return bigBlind; }
    public int getStartingChips() { return startingChips; }
    public long getSeed() { return seed; }
    public boolean isDuplicateDeals() { return duplicateDeals; }
    public boolean isResetStacksEachHand() { return resetStacksEachHand; }
    public int getTraceSampleCount() { return traceSampleCount; }

    public static final class Builder {
        private int hands = 200;
        private int smallBlind = 5;
        private int bigBlind = 10;
        private int startingChips = 1000;
        private long seed = 42L;
        private boolean duplicateDeals = true;
        private boolean resetStacksEachHand = true;
        private int traceSampleCount = 3;

        public Builder hands(int hands) { this.hands = Math.max(1, hands); return this; }
        public Builder smallBlind(int sb) { this.smallBlind = Math.max(1, sb); return this; }
        public Builder bigBlind(int bb) { this.bigBlind = Math.max(2, bb); return this; }
        public Builder startingChips(int chips) { this.startingChips = Math.max(10, chips); return this; }
        public Builder seed(long seed) { this.seed = seed; return this; }
        public Builder duplicateDeals(boolean dup) { this.duplicateDeals = dup; return this; }
        public Builder resetStacksEachHand(boolean reset) { this.resetStacksEachHand = reset; return this; }
        public Builder traceSampleCount(int count) { this.traceSampleCount = Math.max(0, count); return this; }

        public ArenaConfig build() {
            return new ArenaConfig(this);
        }
    }
}
