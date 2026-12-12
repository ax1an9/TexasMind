package com.texasholdem.ai.algo;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Immutable, thread-safe MCCFR blueprint holding Nash-approximate average strategies
 * keyed by abstract information set keys.
 */
public final class MccfrBlueprint {
    private final Map<String, double[]> averageStrategies;
    private final Map<String, Integer> visits;
    private final int trainingIterations;

    public MccfrBlueprint(Map<String, double[]> averageStrategies,
                          Map<String, Integer> visits,
                          int trainingIterations) {
        Map<String, double[]> stratCopy = new HashMap<String, double[]>(averageStrategies.size());
        for (Map.Entry<String, double[]> e : averageStrategies.entrySet()) {
            stratCopy.put(e.getKey(), e.getValue().clone());
        }
        this.averageStrategies = Collections.unmodifiableMap(stratCopy);
        this.visits = Collections.unmodifiableMap(new HashMap<String, Integer>(visits));
        this.trainingIterations = trainingIterations;
    }

    public double[] getStrategy(String key) {
        double[] s = averageStrategies.get(key);
        return s != null ? s.clone() : null;
    }

    public int getVisits(String key) {
        Integer v = visits.get(key);
        return v != null ? v.intValue() : 0;
    }

    public int getTrainingIterations() {
        return trainingIterations;
    }

    public int size() {
        return averageStrategies.size();
    }
}
