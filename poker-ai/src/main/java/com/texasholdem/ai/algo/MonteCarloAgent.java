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
 * Pure-domain Monte Carlo Equity + Expected Value (EV) agent with board-texture-aware
 * dynamic sizing, semi-bluffing (draws), and GTO-ratio polarized bluffing.
 * <ul>
 *   <li>Preflop: uses {@link PreflopHandChart} + table position geometry.</li>
 *   <li>Postflop: runs {@link MonteCarloEquity} rollouts + {@link BoardTextureAnalyzer}.</li>
 *   <li>Evaluates EV of every dynamic legal action using pure MDF fold-equity priors
 *       and GTO bluff-to-value balance (zero opponent HUD / MongoDB statistics coupling).</li>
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
        boolean inPosition = "BTN".equals(position) || "CO".equals(position);
        double potOdds = LegalActionGenerator.computePotOdds(state, self);
        int pot = Math.max(1, state.getPot() != null ? state.getPot().getTotalPot() : 0);
        int bigBlind = Math.max(1, state.getBigBlind() > 0 ? state.getBigBlind() : 2);
        int toCall = Math.max(0, state.getCurrentBet() - self.getRoundContribution());

        BoardTextureAnalyzer.Analysis boardInfo = BoardTextureAnalyzer.analyze(
                self.getHoleCards(), state.getBoard(), state.getPhase());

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

        List<Action> legalActions = LegalActionGenerator.generateDynamic(state, self);
        double[] evs = new double[legalActions.size()];
        for (int i = 0; i < legalActions.size(); i++) {
            evs[i] = estimateActionEv(legalActions.get(i), state, self, equity, pot, toCall,
                    activeOpponents, inPosition, boardInfo);
        }

        double[] probs = computeProbabilities(evs, bigBlind);

        // Apply pure-GTO polarized bluff mixing when holding bottom-range hands in good bluff spots
        applyPolarizedBluffMix(probs, legalActions, state, equity, toCall, activeOpponents, inPosition, boardInfo);

        int chosenIdx = sampleIndex(probs, rng);
        Action chosen = legalActions.get(chosenIdx);
        double chosenEv = evs[chosenIdx];
        String intent = DecisionIntent.classify(chosen, equity, boardInfo).name();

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
                "[%s] Equity %.1f%% vs Pot Odds %.1f%% (%s/%s) -> %s (EV %+.2f BB)",
                intent, equity * 100.0d, potOdds * 100.0d, position,
                boardInfo.getTexture().name(),
                LegalActionGenerator.describeAction(chosen), chosenEv / (double) bigBlind);

        AgentDecision.Builder builder = AgentDecision.builder(chosen, AGENT_TYPE)
                .executionPath(AGENT_TYPE)
                .summary(summary)
                .reasoning(summary)
                .confidence(round4(probs[chosenIdx]))
                .latencyMs(latency)
                .metrics(round4(equity), round4(potOdds), round2(chosenEv / (double) bigBlind),
                        simsUsed > 0 ? Integer.valueOf(simsUsed) : null)
                .candidates(candidates)
                .detail("intent", intent)
                .detail("position", position)
                .detail("boardTexture", boardInfo.getTexture().name())
                .detail("activeOpponents", Integer.valueOf(activeOpponents));
        if (boardInfo.hasDraw()) {
            builder.detail("drawType", boardInfo.getDrawType().name());
        }
        if (boardInfo.hasBlocker()) {
            builder.detail("hasBlocker", Boolean.TRUE);
        }
        if (preflopTier != null) {
            builder.detail("preflopTier", preflopTier);
        }
        return builder.build();
    }

    private double estimateActionEv(Action action, GameState state, PlayerState self,
                                    double equity, int pot, int toCall, int activeOpponents,
                                    boolean inPosition, BoardTextureAnalyzer.Analysis boardInfo) {
        ActionType type = action.getType();
        if (type == ActionType.FOLD) {
            return 0.0d;
        }
        if (type == ActionType.CHECK) {
            return equity * pot;
        }
        if (type == ActionType.CALL) {
            int cost = Math.min(toCall, self.getChips());
            // Implied-odds bonus for strong draws on flop/turn
            double effectiveEq = clamp01(equity + 0.35d * boardInfo.getDrawEquityBonus());
            return effectiveEq * (pot + cost) - cost;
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

        // Short-stack all-in call (or facing all-in opponents who cannot fold) has zero fold equity
        int raiseOverCall = Math.max(0, additionalChips - toCall);
        int actableOpponents = countActableOpponents(state, self.getSeatId());
        if (raiseOverCall <= 0 || actableOpponents == 0) {
            double effectiveEq = clamp01(equity + 0.35d * boardInfo.getDrawEquityBonus());
            return effectiveEq * (pot + additionalChips) - additionalChips;
        }

        // Pure game-theoretic MDF-inspired fold equity prior: b / (1 + b), discounted conservatively
        double betRatio = (double) raiseOverCall / (double) Math.max(1, pot + toCall);
        double mdfFold = betRatio / (1.0d + betRatio);
        double singleOppFold = 0.82d * mdfFold;
        if (boardInfo.getTexture() == BoardTextureAnalyzer.BoardTexture.DRY) {
            singleOppFold += 0.05d; // Dry boards generate more folds to c-bets
        }
        if (inPosition) {
            singleOppFold += 0.03d;
        }
        if (boardInfo.hasBlocker() && state.getPhase() == GamePhase.RIVER) {
            singleOppFold += 0.05d; // Nut/flush blocker reduces opponent's calling combos
        }
        singleOppFold = Math.max(0.08d, Math.min(0.68d, singleOppFold));
        double allFoldProb = Math.pow(singleOppFold, actableOpponents);

        // Semi-bluff draw equity retains value even when called on Flop/Turn
        double drawResilience = boardInfo.hasDraw() ? (0.45d * boardInfo.getDrawEquityBonus()) : 0.0d;
        double calledEquity = clamp01(equity * (1.0d - 0.11d * Math.min(1.6d, betRatio)) + drawResilience);

        double evIfFold = pot;
        double evIfCalled = calledEquity * (pot + additionalChips + raiseOverCall) - additionalChips;
        return allFoldProb * evIfFold + (1.0d - allFoldProb) * evIfCalled;
    }

    private int countActableOpponents(GameState state, String selfSeatId) {
        int count = 0;
        for (PlayerState p : state.getPlayers()) {
            if (!p.getSeatId().equals(selfSeatId) && !p.isFolded() && !p.isAllIn() && p.getChips() > 0) {
                count++;
            }
        }
        return count;
    }

    /**
     * Injects bounded, pure-GTO polarized bluff frequency when hero holds bottom-range equity
     * (little showdown value) in favorable geometry (heads-up/2-way, unchecked pot, blocker or position).
     * Never uses opponent history; purely prevents the strategy from being 100% face-up value-only.
     */
    private void applyPolarizedBluffMix(double[] probs, List<Action> actions, GameState state,
                                        double equity, int toCall, int activeOpponents,
                                        boolean inPosition, BoardTextureAnalyzer.Analysis boardInfo) {
        if (temperatureBb <= 1e-6d || activeOpponents > 2 || toCall > 0) {
            return;
        }
        boolean isBluffCandidate = (state.getPhase() != GamePhase.PRE_FLOP)
                && equity < 0.28d
                && (inPosition || boardInfo.hasBlocker() || boardInfo.hasDraw());
        if (!isBluffCandidate) {
            return;
        }

        // Find a non-all-in BET action (prefer medium/overbet for river polarized bluff, small/med for flop/turn)
        int bluffIdx = -1;
        for (int i = 0; i < actions.size(); i++) {
            if (actions.get(i).getType() == ActionType.BET) {
                bluffIdx = i;
                if (state.getPhase() != GamePhase.RIVER) {
                    break; // prefer smaller c-bet bluff on flop/turn
                }
            }
        }
        if (bluffIdx < 0) {
            return;
        }

        // Target bluff mix proportional to GTO ratio (capped conservatively by BetSizingPolicy)
        double targetBluffProb = BetSizingPolicy.BASE_BLUFF_FLOOR
                + (boardInfo.hasBlocker() ? 0.08d : 0.0d)
                + (boardInfo.hasDraw() ? 0.08d : 0.0d)
                + (inPosition ? 0.04d : 0.0d);
        targetBluffProb = Math.min(BetSizingPolicy.MAX_BLUFF_PROB, targetBluffProb);

        if (probs[bluffIdx] >= targetBluffProb) {
            return;
        }
        double delta = targetBluffProb - probs[bluffIdx];
        double otherSum = 1.0d - probs[bluffIdx];
        if (otherSum <= 1e-6d) {
            return;
        }
        double scale = (otherSum - delta) / otherSum;
        for (int i = 0; i < probs.length; i++) {
            if (i == bluffIdx) {
                probs[i] = targetBluffProb;
            } else {
                probs[i] *= scale;
            }
        }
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
