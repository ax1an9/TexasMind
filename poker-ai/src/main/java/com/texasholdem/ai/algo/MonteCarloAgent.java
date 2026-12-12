package com.texasholdem.ai.algo;

import com.texasholdem.ai.AgentDecision;
import com.texasholdem.ai.BuiltinAgent;
import com.texasholdem.ai.CandidateAction;
import com.texasholdem.core.model.Action;
import com.texasholdem.core.model.ActionType;
import com.texasholdem.core.model.GamePhase;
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
 * Pure-domain Monte Carlo Equity + Expected Value (EV) agent.
 * <ul>
 *   <li>Preflop: uses {@link PreflopHandChart} + table position geometry.</li>
 *   <li>Postflop: runs {@link MonteCarloEquity} rollouts against random unseen hands.</li>
 *   <li>Evaluates EV of every legal discrete action using pure pot-odds &amp; game-theoretic
 *       fold-equity priors (zero opponent HUD / MongoDB statistics coupling).</li>
 *   <li>Samples from a temperature-scaled softmax over action EVs for mixed-strategy balance.</li>
 * </ul>
 */
public final class MonteCarloAgent implements BuiltinAgent {
    public static final String AGENT_TYPE = "monte_carlo";

    private final MonteCarloEquity equityEstimator;
    private final int simulations;
    private final double temperatureBb;
    private final Random fixedRng;

    public MonteCarloAgent() {
        this(350, 0.45d, null);
    }

    public MonteCarloAgent(int simulations, double temperatureBb, Random fixedRng) {
        this.equityEstimator = new MonteCarloEquity();
        this.simulations = Math.max(20, simulations);
        this.temperatureBb = Math.max(0.0d, temperatureBb);
        this.fixedRng = fixedRng;
    }

    @Override
    public Action decide(GameState state, PlayerState self) {
        return decideWithMeta(null, state, self).getAction();
    }

    @Override
    public AgentDecision decideWithMeta(String gameId, GameState state, PlayerState self) {
        long t0 = System.currentTimeMillis();
        Random rng = fixedRng != null ? fixedRng : ThreadLocalRandom.current();

        int activeOpponents = countActiveOpponents(state, self);
        String position = PreflopHandChart.positionLabel(state, self);
        double potOdds = LegalActionGenerator.computePotOdds(state, self);
        int pot = Math.max(1, state.getPot() != null ? state.getPot().getTotalPot() : 0);
        int bigBlind = Math.max(1, state.getBigBlind() > 0 ? state.getBigBlind() : 2);
        int toCall = Math.max(0, state.getCurrentBet() - self.getRoundContribution());

        double equity;
        int simsUsed;
        String preflopTier = null;
        if (state.getPhase() == GamePhase.PRE_FLOP || state.getBoard().isEmpty()) {
            double base = PreflopHandChart.multiwayAdjustedStrength(self.getHoleCards(), activeOpponents);
            equity = clamp01(base + PreflopHandChart.positionBonus(position));
            simsUsed = 0;
            preflopTier = PreflopHandChart.tierLabel(self.getHoleCards());
        } else {
            double raw = equityEstimator.estimate(self.getHoleCards(), state.getBoard(),
                    activeOpponents, simulations, rng);
            equity = clamp01(raw + 0.5d * PreflopHandChart.positionBonus(position));
            simsUsed = simulations;
        }

        List<Action> legalActions = LegalActionGenerator.generate(state, self);
        double[] evs = new double[legalActions.size()];
        for (int i = 0; i < legalActions.size(); i++) {
            evs[i] = estimateActionEv(legalActions.get(i), state, self, equity, pot, toCall, activeOpponents);
        }

        double[] probs = computeProbabilities(evs, bigBlind);
        int chosenIdx = sampleIndex(probs, rng);
        Action chosen = legalActions.get(chosenIdx);
        double chosenEv = evs[chosenIdx];

        List<CandidateAction> candidates = new ArrayList<CandidateAction>(legalActions.size());
        for (int i = 0; i < legalActions.size(); i++) {
            Action a = legalActions.get(i);
            candidates.add(new CandidateAction(
                    a.getType().name(),
                    a.getAmount(),
                    round4(probs[i]),
                    round2(evs[i] / (double) bigBlind)));
        }
        Collections.sort(candidates, new Comparator<CandidateAction>() {
            @Override
            public int compare(CandidateAction a, CandidateAction b) {
                return Double.compare(b.getProbability(), a.getProbability());
            }
        });

        long latency = System.currentTimeMillis() - t0;
        String summary = String.format(Locale.US,
                "Equity %.1f%% vs Pot Odds %.1f%% (%s) -> %s (EV %+.2f BB)",
                equity * 100.0d, potOdds * 100.0d, position,
                LegalActionGenerator.describeAction(chosen), chosenEv / (double) bigBlind);

        AgentDecision.Builder builder = AgentDecision.builder(chosen, AGENT_TYPE)
                .executionPath(AGENT_TYPE)
                .summary(summary)
                .reasoning(summary)
                .confidence(probs[chosenIdx])
                .latencyMs(latency)
                .metrics(round4(equity), round4(potOdds), round2(chosenEv / (double) bigBlind),
                        simsUsed > 0 ? Integer.valueOf(simsUsed) : null)
                .candidates(candidates)
                .detail("position", position)
                .detail("activeOpponents", Integer.valueOf(activeOpponents));
        if (preflopTier != null) {
            builder.detail("preflopTier", preflopTier);
        }
        return builder.build();
    }

    private double estimateActionEv(Action action, GameState state, PlayerState self,
                                    double equity, int pot, int toCall, int activeOpponents) {
        ActionType type = action.getType();
        if (type == ActionType.FOLD) {
            return 0.0d;
        }
        if (type == ActionType.CHECK) {
            return equity * pot;
        }
        if (type == ActionType.CALL) {
            int cost = Math.min(toCall, self.getChips());
            return equity * (pot + cost) - cost;
        }

        // Aggressive action: BET / RAISE / ALL_IN
        int additionalChips;
        if (type == ActionType.ALL_IN) {
            additionalChips = self.getChips();
        } else {
            additionalChips = Math.max(0, Math.min(self.getChips(), action.getAmount() - self.getRoundContribution()));
        }
        if (additionalChips <= 0) {
            return equity * pot;
        }

        // Pure game-theoretic fold equity prior based solely on bet-to-pot ratio and opponent count
        double betRatio = (double) additionalChips / (double) Math.max(1, pot);
        double singleOppFold = Math.min(0.55d, 0.14d + 0.24d * Math.min(2.0d, betRatio));
        double allFoldProb = Math.pow(singleOppFold, Math.max(1, activeOpponents));

        // When called, opponent's continuing range is stronger than random -> slight equity discount
        double calledEquity = clamp01(equity * (1.0d - 0.12d * Math.min(1.5d, betRatio)));
        double evIfFold = pot;
        double evIfCalled = calledEquity * (pot + additionalChips * 2.0d) - additionalChips;
        return allFoldProb * evIfFold + (1.0d - allFoldProb) * evIfCalled;
    }

    private double[] computeProbabilities(double[] evs, int bigBlind) {
        int n = evs.length;
        double[] probs = new double[n];
        if (n == 0) {
            return probs;
        }
        double maxEv = evs[0];
        int bestIdx = 0;
        for (int i = 1; i < n; i++) {
            if (evs[i] > maxEv) {
                maxEv = evs[i];
                bestIdx = i;
            }
        }
        if (temperatureBb <= 1e-6d) {
            probs[bestIdx] = 1.0d;
            return probs;
        }

        double denomTemp = temperatureBb * Math.max(1.0d, (double) bigBlind);
        double sum = 0.0d;
        for (int i = 0; i < n; i++) {
            double scaled = Math.max(-20.0d, (evs[i] - maxEv) / denomTemp);
            probs[i] = Math.exp(scaled);
            sum += probs[i];
        }
        for (int i = 0; i < n; i++) {
            probs[i] /= sum;
        }
        return probs;
    }

    private int sampleIndex(double[] probs, Random rng) {
        double r = rng.nextDouble();
        double acc = 0.0d;
        for (int i = 0; i < probs.length; i++) {
            acc += probs[i];
            if (r <= acc) {
                return i;
            }
        }
        return probs.length - 1;
    }

    private int countActiveOpponents(GameState state, PlayerState self) {
        int count = 0;
        for (PlayerState p : state.getPlayers()) {
            if (!p.getSeatId().equals(self.getSeatId()) && !p.isFolded()) {
                count++;
            }
        }
        return Math.max(1, count);
    }

    private static double clamp01(double v) {
        return Math.max(0.0d, Math.min(1.0d, v));
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0d) / 10000.0d;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0d) / 100.0d;
    }
}
