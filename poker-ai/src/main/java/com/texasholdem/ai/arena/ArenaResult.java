package com.texasholdem.ai.arena;

import com.texasholdem.ai.AgentDecision;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Aggregated results of a headless {@link AgentArena} benchmark match.
 */
public final class ArenaResult {
    private final int totalHandsPlayed;
    private final int bigBlind;
    private final long elapsedMs;
    private final List<AgentStats> stats;
    private final List<TraceSample> traceSamples;

    public ArenaResult(int totalHandsPlayed, int bigBlind, long elapsedMs,
                       List<AgentStats> stats, List<TraceSample> traceSamples) {
        this.totalHandsPlayed = totalHandsPlayed;
        this.bigBlind = bigBlind;
        this.elapsedMs = elapsedMs;
        this.stats = Collections.unmodifiableList(new ArrayList<AgentStats>(stats));
        this.traceSamples = Collections.unmodifiableList(new ArrayList<TraceSample>(traceSamples));
    }

    public int getTotalHandsPlayed() { return totalHandsPlayed; }
    public int getBigBlind() { return bigBlind; }
    public long getElapsedMs() { return elapsedMs; }
    public List<AgentStats> getStats() { return stats; }
    public List<TraceSample> getTraceSamples() { return traceSamples; }

    public String formatTable() {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.US,
                "=== AgentArena Results (%d hands, BB=%d, elapsed=%.2fs) ===%n",
                totalHandsPlayed, bigBlind, elapsedMs / 1000.0d));
        sb.append(String.format(Locale.US,
                "%-16s %8s %10s %14s %9s %9s %8s%n",
                "Agent", "Hands", "NetChips", "BB/100 (±95%)", "AvgMs", "P95Ms", "Illegal"));
        sb.append("--------------------------------------------------------------------------------\n");
        for (AgentStats s : stats) {
            sb.append(String.format(Locale.US,
                    "%-16s %8d %+10d %+7.2f (±%4.1f) %8.2f %8.2f %8d%n",
                    s.getName(), s.getHandsPlayed(), s.getNetChips(),
                    s.getBbPer100(), s.getBbPer100Ci95(),
                    s.getAvgLatencyMs(), s.getP95LatencyMs(), s.getIllegalActions()));
        }
        return sb.toString();
    }

    public static final class AgentStats {
        private final String name;
        private final int handsPlayed;
        private final long netChips;
        private final double bbPer100;
        private final double bbPer100Ci95;
        private final double avgLatencyMs;
        private final double p95LatencyMs;
        private final int decisionsCount;
        private final int illegalActions;

        public AgentStats(String name, int handsPlayed, long netChips,
                          double bbPer100, double bbPer100Ci95,
                          double avgLatencyMs, double p95LatencyMs,
                          int decisionsCount, int illegalActions) {
            this.name = name;
            this.handsPlayed = handsPlayed;
            this.netChips = netChips;
            this.bbPer100 = bbPer100;
            this.bbPer100Ci95 = bbPer100Ci95;
            this.avgLatencyMs = avgLatencyMs;
            this.p95LatencyMs = p95LatencyMs;
            this.decisionsCount = decisionsCount;
            this.illegalActions = illegalActions;
        }

        public String getName() { return name; }
        public int getHandsPlayed() { return handsPlayed; }
        public long getNetChips() { return netChips; }
        public double getBbPer100() { return bbPer100; }
        public double getBbPer100Ci95() { return bbPer100Ci95; }
        public double getAvgLatencyMs() { return avgLatencyMs; }
        public double getP95LatencyMs() { return p95LatencyMs; }
        public int getDecisionsCount() { return decisionsCount; }
        public int getIllegalActions() { return illegalActions; }
    }

    public static final class TraceSample {
        private final int handNumber;
        private final String seatId;
        private final String phase;
        private final AgentDecision decision;

        public TraceSample(int handNumber, String seatId, String phase, AgentDecision decision) {
            this.handNumber = handNumber;
            this.seatId = seatId;
            this.phase = phase;
            this.decision = decision;
        }

        public int getHandNumber() { return handNumber; }
        public String getSeatId() { return seatId; }
        public String getPhase() { return phase; }
        public AgentDecision getDecision() { return decision; }
    }
}
