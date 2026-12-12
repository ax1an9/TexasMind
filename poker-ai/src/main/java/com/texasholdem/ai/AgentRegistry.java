package com.texasholdem.ai;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Registry mapping canonical {@code agentType} identifiers (e.g., {@code "simple"},
 * {@code "monte_carlo"}, {@code "mcts"}, {@code "mccfr"}, {@code "react"}) to
 * {@link BuiltinAgent} instances. Used by both live rooms and headless arena experiments.
 */
public final class AgentRegistry {
    private final Map<String, BuiltinAgent> agents;
    private final String defaultType;

    public AgentRegistry(Map<String, BuiltinAgent> agents, String defaultType) {
        this.agents = Collections.unmodifiableMap(new LinkedHashMap<String, BuiltinAgent>(agents));
        this.defaultType = defaultType;
    }

    public BuiltinAgent get(String agentType) {
        if (agentType == null) {
            return null;
        }
        return agents.get(agentType);
    }

    public BuiltinAgent getOrDefault(String agentType) {
        BuiltinAgent found = get(agentType);
        if (found != null) {
            return found;
        }
        return agents.get(defaultType);
    }

    public boolean contains(String agentType) {
        return agentType != null && agents.containsKey(agentType);
    }

    public Set<String> availableTypes() {
        return agents.keySet();
    }

    public String getDefaultType() {
        return defaultType;
    }
}
