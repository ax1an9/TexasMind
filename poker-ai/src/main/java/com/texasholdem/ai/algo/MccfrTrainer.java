package com.texasholdem.ai.algo;

import com.texasholdem.core.engine.GameEngine;
import com.texasholdem.core.model.Action;
import com.texasholdem.core.model.ActionType;
import com.texasholdem.core.model.GameConfig;
import com.texasholdem.core.model.GamePhase;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * External-Sampling Monte Carlo Counterfactual Regret Minimization (MCCFR) self-play trainer
 * running directly against {@code poker-core}'s immutable {@link GameEngine}.
 * Produces a read-only {@link MccfrBlueprint} with zero persistence or opponent-stat coupling.
 */
public final class MccfrTrainer {
    private static final int MAX_RAISES_PER_STREET = 2;
    private static final int STARTING_CHIPS = 500;
    private static final int SMALL_BLIND = 5;
    private static final int BIG_BLIND = 10;

    private final GameEngine engine;

    public MccfrTrainer() {
        this.engine = new GameEngine();
    }

    public MccfrBlueprint train(int iterations, long seed) {
        int iters = Math.max(100, iterations);
        Random rng = new Random(seed);
        GameConfig config = new GameConfig(SMALL_BLIND, BIG_BLIND, 2, STARTING_CHIPS);

        Map<String, NodeData> fineNodes = new HashMap<String, NodeData>(4096);
        Map<String, NodeData> coarseNodes = new HashMap<String, NodeData>(512);

        List<PlayerState> seats = new ArrayList<PlayerState>(2);
        seats.add(new PlayerState("P0", STARTING_CHIPS));
        seats.add(new PlayerState("P1", STARTING_CHIPS));

        for (int i = 0; i < iters; i++) {
            int dealer = (i >> 1) & 1;
            GameState root = engine.startNewHand(config, seats, dealer, rng.nextLong(), i + 1);
            String traverser = (i & 1) == 0 ? "P0" : "P1";
            traverse(root, traverser, 0, root.getPhase(), fineNodes, coarseNodes, rng);
        }

        Map<String, double[]> avgStrategies = new HashMap<String, double[]>(fineNodes.size() + coarseNodes.size());
        Map<String, Integer> visits = new HashMap<String, Integer>(fineNodes.size() + coarseNodes.size());

        exportNodes(fineNodes, avgStrategies, visits);
        exportNodes(coarseNodes, avgStrategies, visits);

        return new MccfrBlueprint(avgStrategies, visits, iters);
    }

    private double traverse(GameState state, String traverserSeat, int streetRaises,
                            GamePhase lastPhase, Map<String, NodeData> fineNodes,
                            Map<String, NodeData> coarseNodes, Random rng) {
        if (state.getPhase() == GamePhase.SETTLED) {
            return terminalUtilityBb(state, traverserSeat);
        }

        PlayerState actor = state.getCurrentPlayer();
        if (actor == null) {
            return terminalUtilityBb(state, traverserSeat);
        }

        int currentStreetRaises = (state.getPhase() == lastPhase) ? streetRaises : 0;
        boolean allowRaise = currentStreetRaises < MAX_RAISES_PER_STREET;
        Action[] slots = MccfrAbstraction.mapLegalSlots(state, actor, allowRaise);

        int legalCount = 0;
        int singleLegalSlot = -1;
        for (int a = 0; a < MccfrAbstraction.NUM_SLOTS; a++) {
            if (slots[a] != null) {
                legalCount++;
                singleLegalSlot = a;
            }
        }
        if (legalCount == 0) {
            return terminalUtilityBb(state, traverserSeat);
        }
        if (legalCount == 1) {
            GameState next = safeApply(state, slots[singleLegalSlot]);
            if (next == null) {
                return terminalUtilityBb(state, traverserSeat);
            }
            return traverse(next, traverserSeat, currentStreetRaises, state.getPhase(),
                    fineNodes, coarseNodes, rng);
        }

        int bucket = MccfrAbstraction.handBucket(MccfrAbstraction.fastStrength(state, actor));
        String fineKey = MccfrAbstraction.infoSetKey(state, actor, bucket);
        String coarseKey = MccfrAbstraction.coarseInfoSetKey(state, actor, bucket);

        NodeData node = fineNodes.get(fineKey);
        if (node == null) {
            node = new NodeData();
            fineNodes.put(fineKey, node);
        }
        NodeData coarse = coarseNodes.get(coarseKey);
        if (coarse == null) {
            coarse = new NodeData();
            coarseNodes.put(coarseKey, coarse);
        }

        double[] strategy = node.currentStrategy(slots);

        if (actor.getSeatId().equals(traverserSeat)) {
            double[] actionValues = new double[MccfrAbstraction.NUM_SLOTS];
            double nodeUtil = 0.0d;

            for (int a = 0; a < MccfrAbstraction.NUM_SLOTS; a++) {
                if (slots[a] == null) {
                    continue;
                }
                GameState next = safeApply(state, slots[a]);
                if (next == null) {
                    continue;
                }
                int nextRaises = isAggressive(slots[a]) ? currentStreetRaises + 1 : currentStreetRaises;
                actionValues[a] = traverse(next, traverserSeat, nextRaises, state.getPhase(),
                        fineNodes, coarseNodes, rng);
                nodeUtil += strategy[a] * actionValues[a];
            }

            node.visits++;
            coarse.visits++;
            for (int a = 0; a < MccfrAbstraction.NUM_SLOTS; a++) {
                if (slots[a] == null) {
                    continue;
                }
                double regret = actionValues[a] - nodeUtil;
                // CFR+ style floor at 0 accelerates convergence significantly
                node.regretSum[a] = Math.max(0.0d, node.regretSum[a] + regret);
                node.strategySum[a] += strategy[a];
                coarse.regretSum[a] = Math.max(0.0d, coarse.regretSum[a] + regret);
                coarse.strategySum[a] += strategy[a];
            }
            return nodeUtil;
        } else {
            // External sampling: sample a single opponent action from its current strategy
            int sampledSlot = sampleSlot(strategy, slots, rng);
            GameState next = safeApply(state, slots[sampledSlot]);
            if (next == null) {
                return terminalUtilityBb(state, traverserSeat);
            }
            int nextRaises = isAggressive(slots[sampledSlot]) ? currentStreetRaises + 1 : currentStreetRaises;
            return traverse(next, traverserSeat, nextRaises, state.getPhase(),
                    fineNodes, coarseNodes, rng);
        }
    }

    private void exportNodes(Map<String, NodeData> source,
                             Map<String, double[]> avgStrategies,
                             Map<String, Integer> visits) {
        for (Map.Entry<String, NodeData> e : source.entrySet()) {
            NodeData data = e.getValue();
            if (data.visits <= 0) {
                continue;
            }
            double sum = 0.0d;
            for (int a = 0; a < MccfrAbstraction.NUM_SLOTS; a++) {
                sum += data.strategySum[a];
            }
            if (sum > 0.0d) {
                double[] avg = new double[MccfrAbstraction.NUM_SLOTS];
                for (int a = 0; a < MccfrAbstraction.NUM_SLOTS; a++) {
                    avg[a] = data.strategySum[a] / sum;
                }
                avgStrategies.put(e.getKey(), avg);
                visits.put(e.getKey(), Integer.valueOf(data.visits));
            }
        }
    }

    private GameState safeApply(GameState state, Action action) {
        try {
            return engine.applyAction(state, action);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return null;
        }
    }

    private boolean isAggressive(Action a) {
        ActionType t = a.getType();
        return t == ActionType.BET || t == ActionType.RAISE || t == ActionType.ALL_IN;
    }

    private int sampleSlot(double[] strategy, Action[] slots, Random rng) {
        double r = rng.nextDouble();
        double acc = 0.0d;
        int lastLegal = 0;
        for (int a = 0; a < MccfrAbstraction.NUM_SLOTS; a++) {
            if (slots[a] == null) {
                continue;
            }
            lastLegal = a;
            acc += strategy[a];
            if (r <= acc) {
                return a;
            }
        }
        return lastLegal;
    }

    private double terminalUtilityBb(GameState terminal, String seatId) {
        for (PlayerState p : terminal.getPlayers()) {
            if (p.getSeatId().equals(seatId)) {
                return (double) (p.getChips() - STARTING_CHIPS) / (double) BIG_BLIND;
            }
        }
        return 0.0d;
    }

    private static final class NodeData {
        final double[] regretSum = new double[MccfrAbstraction.NUM_SLOTS];
        final double[] strategySum = new double[MccfrAbstraction.NUM_SLOTS];
        int visits;

        double[] currentStrategy(Action[] slots) {
            double[] strat = new double[MccfrAbstraction.NUM_SLOTS];
            double normalizingSum = 0.0d;
            int legalCount = 0;
            for (int a = 0; a < MccfrAbstraction.NUM_SLOTS; a++) {
                if (slots[a] == null) {
                    continue;
                }
                legalCount++;
                double posRegret = Math.max(0.0d, regretSum[a]);
                strat[a] = posRegret;
                normalizingSum += posRegret;
            }
            if (normalizingSum > 0.0d) {
                for (int a = 0; a < MccfrAbstraction.NUM_SLOTS; a++) {
                    if (slots[a] != null) {
                        strat[a] /= normalizingSum;
                    }
                }
            } else if (legalCount > 0) {
                double uniform = 1.0d / (double) legalCount;
                for (int a = 0; a < MccfrAbstraction.NUM_SLOTS; a++) {
                    if (slots[a] != null) {
                        strat[a] = uniform;
                    }
                }
            }
            return strat;
        }
    }
}
