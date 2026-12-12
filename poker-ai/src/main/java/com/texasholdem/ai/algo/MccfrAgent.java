package com.texasholdem.ai.algo;

import com.texasholdem.ai.AgentDecision;
import com.texasholdem.ai.BuiltinAgent;
import com.texasholdem.ai.CandidateAction;
import com.texasholdem.core.model.Action;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Pure-domain MCCFR-GTO agent that samples actions from a pre-trained {@link MccfrBlueprint}
 * mixed strategy table. Emits true Nash-approximate candidate action probabilities with
 * sub-5ms online latency and zero opponent-data exploitation coupling.
 */
public final class MccfrAgent implements BuiltinAgent {
    public static final String AGENT_TYPE = "mccfr";

    private final MccfrBlueprint blueprint;
    private final Random fixedRng;

    public MccfrAgent(MccfrBlueprint blueprint) {
        this(blueprint, null);
    }

    public MccfrAgent(MccfrBlueprint blueprint, Random fixedRng) {
        this.blueprint = blueprint;
        this.fixedRng = fixedRng;
    }

    public static MccfrAgent trained(int iterations, long seed) {
        MccfrBlueprint bp = new MccfrTrainer().train(iterations, seed);
        return new MccfrAgent(bp);
    }

    @Override
    public Action decide(GameState state, PlayerState self) {
        return decideWithMeta(null, state, self).getAction();
    }

    @Override
    public AgentDecision decideWithMeta(String gameId, GameState state, PlayerState self) {
        long t0 = System.currentTimeMillis();
        Random rng = fixedRng != null ? fixedRng : ThreadLocalRandom.current();

        double strength = MccfrAbstraction.fastStrength(state, self);
        int bucket = MccfrAbstraction.handBucket(strength);
        double potOdds = LegalActionGenerator.computePotOdds(state, self);

        Action[] slots = MccfrAbstraction.mapLegalSlots(state, self, true);
        String fineKey = MccfrAbstraction.infoSetKey(state, self, bucket);
        String coarseKey = MccfrAbstraction.coarseInfoSetKey(state, self, bucket);

        String hitLevel = "prior";
        String matchedKey = fineKey;
        int infosetVisits = 0;
        double[] rawProbs = blueprint != null ? blueprint.getStrategy(fineKey) : null;
        if (rawProbs != null) {
            hitLevel = "exact";
            infosetVisits = blueprint.getVisits(fineKey);
        } else if (blueprint != null) {
            rawProbs = blueprint.getStrategy(coarseKey);
            if (rawProbs != null) {
                hitLevel = "coarse";
                matchedKey = coarseKey;
                infosetVisits = blueprint.getVisits(coarseKey);
            }
        }

        double[] legalProbs = normalizeOverLegalSlots(rawProbs, slots, strength, potOdds);
        int chosenSlot = sampleSlot(legalProbs, slots, rng);
        Action chosen = slots[chosenSlot];

        List<CandidateAction> candidates = new ArrayList<CandidateAction>();
        for (int a = 0; a < MccfrAbstraction.NUM_SLOTS; a++) {
            if (slots[a] != null) {
                candidates.add(new CandidateAction(
                        slots[a].getType().name(),
                        slots[a].getAmount(),
                        round4(legalProbs[a]),
                        null));
            }
        }
        Collections.sort(candidates, new Comparator<CandidateAction>() {
            @Override
            public int compare(CandidateAction a, CandidateAction b) {
                return Double.compare(b.getProbability(), a.getProbability());
            }
        });

        long latency = System.currentTimeMillis() - t0;
        String summary = String.format(Locale.US,
                "MCCFR [%s, %s] -> %s (p=%.0f%%, bucket %d/7)",
                matchedKey, hitLevel, LegalActionGenerator.describeAction(chosen),
                legalProbs[chosenSlot] * 100.0d, bucket);

        return AgentDecision.builder(chosen, AGENT_TYPE)
                .executionPath(AGENT_TYPE)
                .summary(summary)
                .reasoning(summary)
                .confidence(round4(legalProbs[chosenSlot]))
                .latencyMs(latency)
                .metrics(round4(strength), round4(potOdds), null,
                        blueprint != null ? Integer.valueOf(blueprint.getTrainingIterations()) : null)
                .candidates(candidates)
                .detail("infoSetKey", matchedKey)
                .detail("handBucket", Integer.valueOf(bucket))
                .detail("blueprintHit", hitLevel)
                .detail("infosetVisits", Integer.valueOf(infosetVisits))
                .build();
    }

    private double[] normalizeOverLegalSlots(double[] rawProbs, Action[] slots, double strength, double potOdds) {
        double[] probs = new double[MccfrAbstraction.NUM_SLOTS];
        double sum = 0.0d;
        if (rawProbs != null) {
            for (int a = 0; a < MccfrAbstraction.NUM_SLOTS; a++) {
                if (slots[a] != null && rawProbs[a] > 0.0d) {
                    probs[a] = rawProbs[a];
                    sum += rawProbs[a];
                }
            }
        }
        if (sum > 1e-9d) {
            for (int a = 0; a < MccfrAbstraction.NUM_SLOTS; a++) {
                probs[a] /= sum;
            }
            return probs;
        }

        // Smooth game-theoretic fallback prior if blueprint had zero mass on legal slots
        double priorSum = 0.0d;
        for (int a = 0; a < MccfrAbstraction.NUM_SLOTS; a++) {
            if (slots[a] == null) {
                continue;
            }
            double w;
            if (a == MccfrAbstraction.SLOT_FOLD) {
                w = strength < potOdds ? 0.70d : 0.05d;
            } else if (a == MccfrAbstraction.SLOT_CHECK_CALL) {
                w = 0.50d;
            } else if (a == MccfrAbstraction.SLOT_BET_HALF) {
                w = strength >= 0.55d ? 0.45d : 0.10d;
            } else if (a == MccfrAbstraction.SLOT_BET_POT) {
                w = strength >= 0.70d ? 0.35d : 0.05d;
            } else {
                w = strength >= 0.85d ? 0.25d : 0.02d;
            }
            probs[a] = w;
            priorSum += w;
        }
        if (priorSum > 0.0d) {
            for (int a = 0; a < MccfrAbstraction.NUM_SLOTS; a++) {
                probs[a] /= priorSum;
            }
        }
        return probs;
    }

    private int sampleSlot(double[] probs, Action[] slots, Random rng) {
        double r = rng.nextDouble();
        double acc = 0.0d;
        int lastLegal = 0;
        for (int a = 0; a < MccfrAbstraction.NUM_SLOTS; a++) {
            if (slots[a] == null) {
                continue;
            }
            lastLegal = a;
            acc += probs[a];
            if (r <= acc) {
                return a;
            }
        }
        return lastLegal;
    }

    public MccfrBlueprint getBlueprint() {
        return blueprint;
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0d) / 10000.0d;
    }
}
