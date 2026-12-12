package com.texasholdem.ai.arena;

import com.texasholdem.ai.AgentDecision;
import com.texasholdem.ai.BuiltinAgent;
import com.texasholdem.ai.CandidateAction;
import com.texasholdem.ai.SimpleHoldemAgent;
import com.texasholdem.ai.algo.IsMctsAgent;
import com.texasholdem.ai.algo.MccfrAgent;
import com.texasholdem.ai.algo.MccfrBlueprint;
import com.texasholdem.ai.algo.MccfrTrainer;
import com.texasholdem.ai.algo.MonteCarloAgent;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Standalone CLI entrypoint for running headless {@link AgentArena} experiments directly
 * against {@code poker-core}.
 * <p>
 * Example:
 * {@code --agents simple,monte_carlo,mcts,mccfr --hands 200 --duplicate --seed 42 --mccfr-iters 15000}
 */
public final class ArenaCli {
    private ArenaCli() {
    }

    public static void main(String[] args) {
        String agentsArg = "simple,monte_carlo,mcts,mccfr";
        int hands = 100;
        boolean duplicate = true;
        long seed = 42L;
        int mccfrIters = 15000;
        int mcSims = 250;
        long mctsBudgetMs = 60L;
        int showTraces = 3;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("--agents".equals(arg) && i + 1 < args.length) {
                agentsArg = args[++i];
            } else if ("--hands".equals(arg) && i + 1 < args.length) {
                hands = Integer.parseInt(args[++i]);
            } else if ("--duplicate".equals(arg)) {
                duplicate = true;
            } else if ("--no-duplicate".equals(arg)) {
                duplicate = false;
            } else if ("--seed".equals(arg) && i + 1 < args.length) {
                seed = Long.parseLong(args[++i]);
            } else if ("--mccfr-iters".equals(arg) && i + 1 < args.length) {
                mccfrIters = Integer.parseInt(args[++i]);
            } else if ("--mc-sims".equals(arg) && i + 1 < args.length) {
                mcSims = Integer.parseInt(args[++i]);
            } else if ("--mcts-budget-ms".equals(arg) && i + 1 < args.length) {
                mctsBudgetMs = Long.parseLong(args[++i]);
            } else if ("--show-traces".equals(arg) && i + 1 < args.length) {
                showTraces = Integer.parseInt(args[++i]);
            }
        }

        String[] tokens = agentsArg.split(",");
        Map<String, BuiltinAgent> contestants = new LinkedHashMap<String, BuiltinAgent>();
        MccfrBlueprint sharedBlueprint = null;

        for (int idx = 0; idx < tokens.length; idx++) {
            String type = tokens[idx].trim().toLowerCase(Locale.US);
            if (type.isEmpty()) {
                continue;
            }
            String seatName = contestants.containsKey(type) ? (type + "_" + (idx + 1)) : type;
            if ("simple".equals(type)) {
                contestants.put(seatName, new SimpleHoldemAgent());
            } else if ("monte_carlo".equals(type) || "mc".equals(type)) {
                contestants.put(seatName, new MonteCarloAgent(mcSims, 0.45d, null));
            } else if ("mcts".equals(type)) {
                contestants.put(seatName, new IsMctsAgent(8, 16, mctsBudgetMs, 1.414d, null));
            } else if ("mccfr".equals(type) || "gto".equals(type)) {
                if (sharedBlueprint == null) {
                    long t0 = System.currentTimeMillis();
                    sharedBlueprint = new MccfrTrainer().train(mccfrIters, seed);
                    System.out.printf(Locale.US, "Trained MCCFR blueprint (%d iters, %d infosets) in %dms%n",
                            mccfrIters, sharedBlueprint.size(), System.currentTimeMillis() - t0);
                }
                contestants.put(seatName, new MccfrAgent(sharedBlueprint));
            } else {
                throw new IllegalArgumentException("Unknown agent type: " + type);
            }
        }

        ArenaConfig config = ArenaConfig.builder()
                .hands(hands)
                .seed(seed)
                .duplicateDeals(duplicate)
                .traceSampleCount(showTraces)
                .build();

        ArenaResult result = new AgentArena().runMatch(contestants, config);
        System.out.println(result.formatTable());

        if (!result.getTraceSamples().isEmpty()) {
            System.out.println("=== Sample Decision Traces ===");
            for (ArenaResult.TraceSample sample : result.getTraceSamples()) {
                AgentDecision d = sample.getDecision();
                System.out.printf(Locale.US, "[Hand #%d | %s | %s | %s] %s%n",
                        sample.getHandNumber(), sample.getSeatId(), sample.getPhase(),
                        d.getAgentType(), d.getSummary());
                StringBuilder candStr = new StringBuilder("  Candidates: ");
                for (int i = 0; i < d.getCandidates().size(); i++) {
                    CandidateAction c = d.getCandidates().get(i);
                    if (i > 0) candStr.append(" | ");
                    candStr.append(c.getActionType());
                    if (c.getAmount() > 0) candStr.append(" ").append(c.getAmount());
                    candStr.append(String.format(Locale.US, " (%.0f%%", c.getProbability() * 100.0d));
                    if (c.getEv() != null) {
                        candStr.append(String.format(Locale.US, ", EV %+.2f", c.getEv().doubleValue()));
                    }
                    candStr.append(")");
                }
                System.out.println(candStr.toString());
            }
        }
    }
}
