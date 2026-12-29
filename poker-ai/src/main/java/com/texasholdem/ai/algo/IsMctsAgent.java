package com.texasholdem.ai.algo;

import com.texasholdem.ai.AgentDecision;
import com.texasholdem.ai.BuiltinAgent;
import com.texasholdem.ai.CandidateAction;
import com.texasholdem.core.engine.GameEngine;
import com.texasholdem.core.model.Action;
import com.texasholdem.core.model.ActionType;
import com.texasholdem.core.model.GamePhase;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Determinized Information-Set Monte Carlo Tree Search (IS-MCTS) agent.
 * <p>
 * Samples plausible hidden opponent hands and remaining deck via {@link GameStateSanitizer#determinize},
 * expands a shared information-set action tree using UCB1 and {@code poker-core}'s immutable
 * {@link GameEngine#applyAction(GameState, Action)}, and plays out leaves to {@link GamePhase#SETTLED}
 * with a fast heuristic rollout policy. Zero coupling to opponent HUD statistics.
 */
public final class IsMctsAgent implements BuiltinAgent {
    public static final String AGENT_TYPE = "mcts";

    private static final double DEFAULT_UCB_C = 1.414d;

    private final GameEngine engine;
    private final int determinizations;
    private final int iterationsPerDeterminization;
    private final long timeBudgetMs;
    private final double ucbConstant;
    private final Random fixedRng;

    public IsMctsAgent() {
        this(10, 20, 150L, DEFAULT_UCB_C, null);
    }

    public IsMctsAgent(int determinizations, int iterationsPerDeterminization,
                       long timeBudgetMs, double ucbConstant, Random fixedRng) {
        this.engine = new GameEngine();
        this.determinizations = Math.max(1, determinizations);
        this.iterationsPerDeterminization = Math.max(2, iterationsPerDeterminization);
        this.timeBudgetMs = Math.max(10L, timeBudgetMs);
        this.ucbConstant = ucbConstant;
        this.fixedRng = fixedRng;
    }

    @Override
    public Action decide(GameState state, PlayerState self) {
        return decideWithMeta(null, state, self).getAction();
    }

    @Override
    public AgentDecision decideWithMeta(String gameId, GameState state, PlayerState self) {
        long t0 = System.currentTimeMillis();
        long deadline = t0 + timeBudgetMs;
        Random rng = fixedRng != null ? fixedRng : ThreadLocalRandom.current();

        List<Action> rootActions = LegalActionGenerator.generateDynamic(state, self);
        if (rootActions.size() == 1) {
            Action only = rootActions.get(0);
            CandidateAction c = new CandidateAction(only.getType().name(), only.getAmount(), 1.0d, 0.0d);
            return AgentDecision.builder(only, AGENT_TYPE)
                    .executionPath(AGENT_TYPE)
                    .summary("Only one legal action: " + LegalActionGenerator.describeAction(only))
                    .confidence(1.0d)
                    .latencyMs(System.currentTimeMillis() - t0)
                    .addCandidate(c)
                    .build();
        }

        int bigBlind = Math.max(1, state.getBigBlind() > 0 ? state.getBigBlind() : 2);
        int heroStartChips = self.getChips() + self.getTotalContribution();
        double potOdds = LegalActionGenerator.computePotOdds(state, self);

        TreeNode root = new TreeNode(null, null);
        int totalSimulations = 0;
        int completedDeterminizations = 0;
        int maxDepthReached = 0;

        for (int d = 0; d < determinizations; d++) {
            if (d > 0 && System.currentTimeMillis() >= deadline) {
                break;
            }
            GameState world = GameStateSanitizer.determinize(state, self.getSeatId(), rng);
            completedDeterminizations++;

            for (int iter = 0; iter < iterationsPerDeterminization; iter++) {
                if (iter > 0 && (iter & 3) == 0 && System.currentTimeMillis() >= deadline) {
                    break;
                }
                int depth = runIteration(root, world, self.getSeatId(), heroStartChips, bigBlind, rng);
                if (depth > maxDepthReached) {
                    maxDepthReached = depth;
                }
                totalSimulations++;
            }
        }

        // Aggregate root children aligned with rootActions
        Action bestAction = rootActions.get(0);
        int bestVisits = -1;
        double bestAvgEv = Double.NEGATIVE_INFINITY;
        int totalRootVisits = 0;

        for (Action a : rootActions) {
            TreeNode child = root.children.get(actionKey(a));
            if (child != null) {
                totalRootVisits += child.visits;
            }
        }

        List<CandidateAction> candidates = new ArrayList<CandidateAction>(rootActions.size());
        for (Action a : rootActions) {
            TreeNode child = root.children.get(actionKey(a));
            int visits = child != null ? child.visits : 0;
            double avgEv = (child != null && visits > 0) ? (child.totalReward / (double) visits) : 0.0d;
            double prob = totalRootVisits > 0 ? ((double) visits / (double) totalRootVisits) : (1.0d / rootActions.size());

            candidates.add(new CandidateAction(
                    a.getType().name(),
                    a.getAmount(),
                    round4(prob),
                    round2(avgEv)));

            if (visits > bestVisits || (visits == bestVisits && avgEv > bestAvgEv)) {
                bestVisits = visits;
                bestAvgEv = avgEv;
                bestAction = a;
            }
        }

        Collections.sort(candidates, new Comparator<CandidateAction>() {
            @Override
            public int compare(CandidateAction a, CandidateAction b) {
                return Double.compare(b.getProbability(), a.getProbability());
            }
        });

        double confidence = totalRootVisits > 0 ? ((double) Math.max(0, bestVisits) / (double) totalRootVisits) : 0.0d;
        long latency = System.currentTimeMillis() - t0;
        String summary = String.format(Locale.US,
                "IS-MCTS (%d worlds, %d sims) -> %s (visit %.0f%%, EV %+.2f BB)",
                completedDeterminizations, totalSimulations,
                LegalActionGenerator.describeAction(bestAction),
                confidence * 100.0d, bestAvgEv == Double.NEGATIVE_INFINITY ? 0.0d : bestAvgEv);

        return AgentDecision.builder(bestAction, AGENT_TYPE)
                .executionPath(AGENT_TYPE)
                .summary(summary)
                .reasoning(summary)
                .confidence(round4(confidence))
                .latencyMs(latency)
                .metrics(null, round4(potOdds),
                        bestAvgEv == Double.NEGATIVE_INFINITY ? null : Double.valueOf(round2(bestAvgEv)),
                        Integer.valueOf(totalSimulations))
                .candidates(candidates)
                .detail("determinizations", Integer.valueOf(completedDeterminizations))
                .detail("maxDepth", Integer.valueOf(maxDepthReached))
                .detail("ucbC", Double.valueOf(ucbConstant))
                .build();
    }

    private int runIteration(TreeNode root, GameState world, String heroSeatId,
                             int heroStartChips, int bigBlind, Random rng) {
        TreeNode node = root;
        GameState current = world;
        List<TreeNode> path = new ArrayList<TreeNode>(8);
        path.add(root);

        int depth = 0;
        int maxTreeDepth = 6;

        // 1. Selection & Expansion
        while (current.getPhase() != GamePhase.SETTLED && depth < maxTreeDepth) {
            PlayerState actor = current.getCurrentPlayer();
            if (actor == null) {
                break;
            }
            List<Action> legal = LegalActionGenerator.generateDynamic(current, actor);
            if (legal.isEmpty()) {
                break;
            }

            // Look for an untried legal action at this node
            Action untried = null;
            for (Action a : legal) {
                if (!node.children.containsKey(actionKey(a))) {
                    untried = a;
                    break;
                }
            }

            if (untried != null) {
                GameState next = safeApply(current, untried);
                if (next == null) {
                    break;
                }
                TreeNode child = new TreeNode(actor.getSeatId(), untried);
                node.children.put(actionKey(untried), child);
                path.add(child);
                current = next;
                depth++;
                break; // expand one node then rollout
            }

            // All legal actions expanded -> select via UCB1 (maximize for hero, minimize for opponents)
            boolean isHeroTurn = heroSeatId.equals(actor.getSeatId());
            TreeNode chosenChild = selectUcb(node, legal, isHeroTurn);
            if (chosenChild == null) {
                break;
            }
            GameState next = safeApply(current, chosenChild.action);
            if (next == null) {
                break;
            }
            path.add(chosenChild);
            node = chosenChild;
            current = next;
            depth++;
        }

        // 2. Rollout to SETTLED using fast draw- & pot-odds-aware heuristic policy
        int rolloutSteps = 0;
        while (current.getPhase() != GamePhase.SETTLED && rolloutSteps < 40) {
            PlayerState actor = current.getCurrentPlayer();
            if (actor == null) {
                break;
            }
            Action rolloutAction = fastRolloutAction(current, actor, rng);
            GameState next = safeApply(current, rolloutAction);
            if (next == null) {
                List<Action> fallback = LegalActionGenerator.generate(current, actor, null);
                if (fallback.isEmpty()) {
                    break;
                }
                next = safeApply(current, fallback.get(rng.nextInt(fallback.size())));
                if (next == null) {
                    break;
                }
            }
            current = next;
            rolloutSteps++;
        }

        // 3. Evaluate terminal utility for hero in BB units
        double rewardBb = computeHeroRewardBb(current, heroSeatId, heroStartChips, bigBlind);

        // 4. Backpropagate
        for (TreeNode n : path) {
            n.visits++;
            n.totalReward += rewardBb;
        }
        return depth;
    }

    private Action fastRolloutAction(GameState state, PlayerState actor, Random rng) {
        double strength = MccfrAbstraction.fastStrength(state, actor);
        double potOdds = LegalActionGenerator.computePotOdds(state, actor);
        List<Action> legal = LegalActionGenerator.generate(state, actor, new double[]{BetSizingPolicy.HALF_POT});
        if (legal.size() == 1) {
            return legal.get(0);
        }
        int toCall = Math.max(0, state.getCurrentBet() - actor.getRoundContribution());
        if (toCall == 0) {
            if (strength >= 0.62d || (strength < 0.25d && rng.nextDouble() < BetSizingPolicy.BASE_BLUFF_FLOOR)) {
                for (Action a : legal) {
                    if (a.getType() == ActionType.BET) {
                        return a;
                    }
                }
            }
            return legal.get(0); // CHECK
        }
        if (strength + 0.05d < potOdds && rng.nextDouble() > 0.08d) {
            return legal.get(0); // FOLD
        }
        if (strength >= 0.72d && rng.nextDouble() < 0.65d) {
            for (Action a : legal) {
                if (a.getType() == ActionType.RAISE) {
                    return a;
                }
            }
        }
        for (Action a : legal) {
            if (a.getType() == ActionType.CALL || a.getType() == ActionType.ALL_IN) {
                return a;
            }
        }
        return legal.get(0);
    }

    private TreeNode selectUcb(TreeNode parent, List<Action> legal, boolean maximizeHero) {
        TreeNode best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        double logParent = Math.log(Math.max(1, parent.visits));

        for (Action a : legal) {
            TreeNode child = parent.children.get(actionKey(a));
            if (child == null) {
                continue;
            }
            double mean = child.visits > 0 ? (child.totalReward / (double) child.visits) : 0.0d;
            double value = maximizeHero ? mean : -mean;
            double explore = ucbConstant * Math.sqrt(logParent / Math.max(1, child.visits));
            double score = value + explore;
            if (score > bestScore) {
                bestScore = score;
                best = child;
            }
        }
        return best;
    }

    private GameState safeApply(GameState state, Action action) {
        try {
            return engine.applyAction(state, action);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return null;
        }
    }

    private double computeHeroRewardBb(GameState terminal, String heroSeatId, int heroStartChips, int bigBlind) {
        for (PlayerState p : terminal.getPlayers()) {
            if (p.getSeatId().equals(heroSeatId)) {
                double expectedChips = p.getChips();
                if (terminal.getPhase() != GamePhase.SETTLED && !p.isFolded()) {
                    double strength = MccfrAbstraction.fastStrength(terminal, p);
                    expectedChips += strength * terminal.getPot().getTotalPot();
                }
                return (expectedChips - heroStartChips) / (double) bigBlind;
            }
        }
        return 0.0d;
    }

    private static String actionKey(Action a) {
        return a.getType().name() + ":" + a.getAmount();
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0d) / 10000.0d;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0d) / 100.0d;
    }

    private static final class TreeNode {
        final String actorSeatId;
        final Action action;
        final Map<String, TreeNode> children = new LinkedHashMap<String, TreeNode>();
        int visits;
        double totalReward;

        TreeNode(String actorSeatId, Action action) {
            this.actorSeatId = actorSeatId;
            this.action = action;
        }
    }
}
