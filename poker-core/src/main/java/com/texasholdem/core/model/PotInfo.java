package com.texasholdem.core.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class PotInfo {
    private final PotSlice mainPotSlice;
    private final List<PotSlice> sidePots;

    public PotInfo(PotSlice mainPotSlice, List<PotSlice> sidePots) {
        this.mainPotSlice = mainPotSlice;
        this.sidePots = Collections.unmodifiableList(new ArrayList<PotSlice>(sidePots));
    }

    public int getMainPot() {
        return mainPotSlice != null ? mainPotSlice.getAmount() : 0;
    }

    public PotSlice getMainPotSlice() {
        return mainPotSlice;
    }

    public List<PotSlice> getSidePots() {
        return sidePots;
    }

    public int getTotalPot() {
        int total = getMainPot();
        for (PotSlice sidePot : sidePots) {
            total += sidePot.getAmount();
        }
        return total;
    }

    public static PotInfo empty() {
        return new PotInfo(null, Collections.<PotSlice>emptyList());
    }

    public static PotInfo fromPlayers(List<PlayerState> players) {
        int totalMoney = 0;
        List<Integer> contenderThresholds = new ArrayList<Integer>();
        for (PlayerState player : players) {
            totalMoney += player.getTotalContribution();
            if (!player.isFolded() && player.getTotalContribution() > 0) {
                contenderThresholds.add(player.getTotalContribution());
            }
        }
        if (totalMoney <= 0) {
            return empty();
        }

        // Fallback if no non-folded player contributed (e.g. everyone folded except a 0-contribution seat)
        if (contenderThresholds.isEmpty()) {
            List<String> eligible = new ArrayList<String>();
            for (PlayerState player : players) {
                if (!player.isFolded()) {
                    eligible.add(player.getSeatId());
                }
            }
            return new PotInfo(new PotSlice(totalMoney, totalMoney, eligible), Collections.<PotSlice>emptyList());
        }

        Collections.sort(contenderThresholds);
        List<Integer> uniqueThresholds = new ArrayList<Integer>();
        Integer previous = null;
        for (Integer threshold : contenderThresholds) {
            if (!threshold.equals(previous)) {
                uniqueThresholds.add(threshold);
            }
            previous = threshold;
        }

        List<PotSlice> slices = new ArrayList<PotSlice>();
        int previousThreshold = 0;
        int allocated = 0;
        for (int i = 0; i < uniqueThresholds.size(); i++) {
            int threshold = uniqueThresholds.get(i);
            int amount = 0;
            List<String> eligible = new ArrayList<String>();
            for (PlayerState player : players) {
                int contrib = player.getTotalContribution();
                if (contrib > previousThreshold) {
                    amount += Math.min(contrib, threshold) - previousThreshold;
                }
                if (!player.isFolded() && contrib >= threshold) {
                    eligible.add(player.getSeatId());
                }
            }
            allocated += amount;
            // Fold any excess dead money from folded players above the highest contender threshold
            // into the final eligible slice so chips are strictly conserved.
            if (i == uniqueThresholds.size() - 1 && allocated < totalMoney) {
                amount += (totalMoney - allocated);
                allocated = totalMoney;
            }
            if (amount > 0) {
                slices.add(new PotSlice(amount, threshold, eligible));
            }
            previousThreshold = threshold;
        }

        if (slices.isEmpty()) {
            return empty();
        }
        PotSlice mainPot = slices.get(0);
        List<PotSlice> sidePots = slices.size() > 1
                ? slices.subList(1, slices.size())
                : Collections.<PotSlice>emptyList();
        return new PotInfo(mainPot, sidePots);
    }
}
