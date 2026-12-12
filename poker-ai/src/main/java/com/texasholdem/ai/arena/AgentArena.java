package com.texasholdem.ai.arena;

import com.texasholdem.ai.AgentDecision;
import com.texasholdem.ai.BuiltinAgent;
import com.texasholdem.ai.algo.GameStateSanitizer;
import com.texasholdem.core.engine.GameEngine;
import com.texasholdem.core.model.Action;
import com.texasholdem.core.model.CheckAction;
import com.texasholdem.core.model.FoldAction;
import com.texasholdem.core.model.GameConfig;
import com.texasholdem.core.model.GamePhase;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Headless experiment harness that runs {@link BuiltinAgent} matchups directly against
 * {@code poker-core}'s {@link GameEngine} with zero Spring, MongoDB, WebSocket, or gRPC dependencies.
 * <p>
 * Enforces:
 * <ul>
 *   <li>Hidden-information fairness via {@link GameStateSanitizer#sanitize(GameState, String)}</li>
 *   <li>Chip conservation invariant after every single hand</li>
 *   <li>Optional 2-player Duplicate Deals (same deck seed, swapped seats) to cut variance</li>
 * </ul>
 */
public final class AgentArena {
    private static final int MAX_ACTIONS_PER_HAND = 120;

    private final GameEngine engine;

    public AgentArena() {
        this(new GameEngine());
    }

    public AgentArena(GameEngine engine) {
        this.engine = engine;
    }

    public ArenaResult runMatch(Map<String, BuiltinAgent> contestants, ArenaConfig config) {
        if (contestants == null || contestants.size() < 2) {
            throw new IllegalArgumentException("At least 2 contestants are required");
        }
        if (contestants.size() > 9) {
            throw new IllegalArgumentException("At most 9 contestants are supported");
        }

        long t0 = System.currentTimeMillis();
        List<String> names = new ArrayList<String>(contestants.keySet());
        Map<String, Accumulator> accMap = new LinkedHashMap<String, Accumulator>();
        for (String name : names) {
            accMap.put(name, new Accumulator(name));
        }

        boolean useDuplicate = config.isDuplicateDeals() && names.size() == 2;
        GameConfig gameConfig = new GameConfig(
                config.getSmallBlind(), config.getBigBlind(), names.size(), config.getStartingChips());
        Random seedRng = new Random(config.getSeed());
        List<ArenaResult.TraceSample> traces = new ArrayList<ArenaResult.TraceSample>();

        Map<String, Integer> persistentStacks = new LinkedHashMap<String, Integer>();
        for (String name : names) {
            persistentStacks.put(name, Integer.valueOf(config.getStartingChips()));
        }

        int totalHandsPlayed = 0;
        int pairsOrHands = useDuplicate ? Math.max(1, config.getHands() / 2) : config.getHands();

        for (int i = 0; i < pairsOrHands; i++) {
            long deckSeed = seedRng.nextLong();
            if (useDuplicate) {
                // Hand A: original seat order
                totalHandsPlayed++;
                playSingleHand(names, contestants, accMap, gameConfig, config, persistentStacks,
                        i % 2, deckSeed, totalHandsPlayed, traces);

                // Hand B: swapped seat order on the exact same deck seed
                List<String> swapped = new ArrayList<String>(2);
                swapped.add(names.get(1));
                swapped.add(names.get(0));
                totalHandsPlayed++;
                playSingleHand(swapped, contestants, accMap, gameConfig, config, persistentStacks,
                        i % 2, deckSeed, totalHandsPlayed, traces);
            } else {
                totalHandsPlayed++;
                int dealer = i % names.size();
                playSingleHand(names, contestants, accMap, gameConfig, config, persistentStacks,
                        dealer, deckSeed, totalHandsPlayed, traces);
            }
        }

        List<ArenaResult.AgentStats> stats = new ArrayList<ArenaResult.AgentStats>(names.size());
        for (String name : names) {
            stats.add(accMap.get(name).toStats(config.getBigBlind()));
        }
        Collections.sort(stats, new Comparator<ArenaResult.AgentStats>() {
            @Override
            public int compare(ArenaResult.AgentStats a, ArenaResult.AgentStats b) {
                return Double.compare(b.getBbPer100(), a.getBbPer100());
            }
        });

        return new ArenaResult(totalHandsPlayed, config.getBigBlind(),
                System.currentTimeMillis() - t0, stats, traces);
    }

    private void playSingleHand(List<String> seatOrder,
                                Map<String, BuiltinAgent> contestants,
                                Map<String, Accumulator> accMap,
                                GameConfig gameConfig,
                                ArenaConfig arenaConfig,
                                Map<String, Integer> persistentStacks,
                                int dealerPosition,
                                long deckSeed,
                                int handNumber,
                                List<ArenaResult.TraceSample> traces) {
        List<PlayerState> seats = new ArrayList<PlayerState>(seatOrder.size());
        Map<String, Integer> startChips = new LinkedHashMap<String, Integer>();
        int initialTotalChips = 0;

        for (String seatId : seatOrder) {
            int chips = arenaConfig.isResetStacksEachHand()
                    ? arenaConfig.getStartingChips()
                    : persistentStacks.get(seatId).intValue();
            if (chips <= 0) {
                chips = arenaConfig.getStartingChips();
            }
            startChips.put(seatId, Integer.valueOf(chips));
            initialTotalChips += chips;
            seats.add(new PlayerState(seatId, chips));
        }

        GameState state = engine.startNewHand(gameConfig, seats, dealerPosition, deckSeed, handNumber);
        int actionsTaken = 0;

        while (state.getPhase() != GamePhase.SETTLED && actionsTaken < MAX_ACTIONS_PER_HAND) {
            PlayerState actor = state.getCurrentPlayer();
            if (actor == null) {
                break;
            }
            String seatId = actor.getSeatId();
            BuiltinAgent agent = contestants.get(seatId);
            Accumulator acc = accMap.get(seatId);

            // Enforce hidden-information fairness before handing state to agent
            GameState sanitized = GameStateSanitizer.sanitize(state, seatId);
            PlayerState sanitizedSelf = findPlayer(sanitized, seatId);

            long t0 = System.nanoTime();
            AgentDecision decision = agent.decideWithMeta("arena_" + handNumber, sanitized, sanitizedSelf);
            double latencyMs = (System.nanoTime() - t0) / 1_000_000.0d;
            acc.recordLatency(latencyMs);

            if (traces.size() < arenaConfig.getTraceSampleCount()
                    && decision != null
                    && decision.getCandidates() != null
                    && !decision.getCandidates().isEmpty()) {
                traces.add(new ArenaResult.TraceSample(
                        handNumber, seatId, state.getPhase().name(), decision));
            }

            Action action = decision != null ? decision.getAction() : null;
            GameState nextState = null;
            if (action != null) {
                try {
                    nextState = engine.applyAction(state, action);
                } catch (IllegalArgumentException | IllegalStateException e) {
                    acc.illegalActions++;
                }
            } else {
                acc.illegalActions++;
            }

            if (nextState == null) {
                Action safe = (actor.getRoundContribution() == state.getCurrentBet())
                        ? new CheckAction(seatId)
                        : new FoldAction(seatId);
                nextState = engine.applyAction(state, safe);
            }

            state = nextState;
            actionsTaken++;
        }

        // Verify chip conservation invariant
        int finalTotalChips = 0;
        for (PlayerState p : state.getPlayers()) {
            finalTotalChips += p.getChips();
            int delta = p.getChips() - startChips.get(p.getSeatId()).intValue();
            accMap.get(p.getSeatId()).recordHandDelta(delta);
            if (!arenaConfig.isResetStacksEachHand()) {
                persistentStacks.put(p.getSeatId(), Integer.valueOf(p.getChips()));
            }
        }
        if (finalTotalChips != initialTotalChips) {
            throw new IllegalStateException("Chip conservation violated on hand #" + handNumber
                    + ": expected " + initialTotalChips + " but got " + finalTotalChips);
        }
    }

    private PlayerState findPlayer(GameState state, String seatId) {
        for (PlayerState p : state.getPlayers()) {
            if (p.getSeatId().equals(seatId)) {
                return p;
            }
        }
        return null;
    }

    private static final class Accumulator {
        final String name;
        int handsPlayed;
        long netChips;
        double sumDeltaSq;
        final List<Double> latenciesMs = new ArrayList<Double>();
        int illegalActions;

        Accumulator(String name) {
            this.name = name;
        }

        void recordHandDelta(int delta) {
            handsPlayed++;
            netChips += delta;
            sumDeltaSq += (double) delta * (double) delta;
        }

        void recordLatency(double ms) {
            latenciesMs.add(Double.valueOf(ms));
        }

        ArenaResult.AgentStats toStats(int bigBlind) {
            double bb = Math.max(1.0d, (double) bigBlind);
            double meanChips = handsPlayed > 0 ? ((double) netChips / (double) handsPlayed) : 0.0d;
            double bbPer100 = (meanChips / bb) * 100.0d;

            double ci95 = 0.0d;
            if (handsPlayed > 1) {
                double variance = Math.max(0.0d, (sumDeltaSq / (double) handsPlayed) - (meanChips * meanChips));
                double stdErrChips = Math.sqrt(variance / (double) handsPlayed);
                ci95 = 1.96d * (stdErrChips / bb) * 100.0d;
            }

            double avgMs = 0.0d;
            double p95Ms = 0.0d;
            if (!latenciesMs.isEmpty()) {
                double total = 0.0d;
                for (Double d : latenciesMs) {
                    total += d.doubleValue();
                }
                avgMs = total / (double) latenciesMs.size();
                List<Double> sorted = new ArrayList<Double>(latenciesMs);
                Collections.sort(sorted);
                int idx = Math.min(sorted.size() - 1, (int) Math.floor(0.95d * (sorted.size() - 1)));
                p95Ms = sorted.get(idx).doubleValue();
            }

            return new ArenaResult.AgentStats(
                    name, handsPlayed, netChips, bbPer100, ci95, avgMs, p95Ms,
                    latenciesMs.size(), illegalActions);
        }
    }
}
