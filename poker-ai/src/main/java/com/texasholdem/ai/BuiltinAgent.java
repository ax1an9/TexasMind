package com.texasholdem.ai;

import com.texasholdem.core.model.Action;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;

public interface BuiltinAgent {
    Action decide(GameState state, PlayerState self);

    default Action decide(String gameId, GameState state, PlayerState self) {
        return decide(state, self);
    }

    default AgentDecision decideWithMeta(String gameId, GameState state, PlayerState self) {
        long t0 = System.currentTimeMillis();
        Action action = decide(gameId, state, self);
        long elapsed = System.currentTimeMillis() - t0;
        return AgentDecision.simple(action, elapsed);
    }
}
