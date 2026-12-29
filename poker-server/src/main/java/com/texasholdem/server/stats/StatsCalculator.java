package com.texasholdem.server.stats;

import com.texasholdem.core.model.*;
import lombok.Data;

import java.util.List;

public class StatsCalculator {

    @Data
    public static class HandStatsUpdate {
        private boolean vpip = false;
        private boolean pfr = false;
        private boolean threeBetOpportunity = false;
        private boolean threeBet = false;
        private int aggressiveActions = 0;
        private int postFlopActions = 0;
        private boolean reachedShowdown = false;
        private boolean wonAtShowdown = false;
        private boolean facesCbet = false;
        private boolean foldedToCbet = false;
    }

    public static HandStatsUpdate analyzeHand(GameState state, String playerId) {
        return analyzeHand(state, playerId, 0);
    }

    public static HandStatsUpdate analyzeHand(GameState state, String playerId, int chipDelta) {
        HandStatsUpdate update = new HandStatsUpdate();
        List<Action> actions = state.getActionHistory();

        update.setVpip(hasVoluntaryEntry(actions, playerId));
        update.setPfr(hasPreflopRaise(actions, playerId));
        analyzeThreeBet(actions, playerId, update);
        analyzeAggression(actions, playerId, update);

        PlayerState player = findPlayer(state, playerId);
        boolean playerFolded = player != null && player.isFolded();
        boolean reachedShowdown = state.getPhase() == GamePhase.SETTLED
                && !playerFolded
                && hasMultiplePlayersAtShowdown(state);
        update.setReachedShowdown(reachedShowdown);

        if (reachedShowdown) {
            update.setWonAtShowdown(chipDelta >= 0);
        }

        analyzeFoldToCbet(actions, playerId, update);
        return update;
    }

    private static boolean hasVoluntaryEntry(List<Action> actions, String playerId) {
        for (Action a : actions) {
            if (a.getPhase() != null && a.getPhase() != GamePhase.PRE_FLOP) continue;
            if (!a.getPlayerId().equals(playerId)) continue;
            if (a.getType() == ActionType.CALL || a.getType() == ActionType.RAISE
                    || a.getType() == ActionType.BET || a.getType() == ActionType.ALL_IN) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasPreflopRaise(List<Action> actions, String playerId) {
        for (Action a : actions) {
            if (a.getPhase() != null && a.getPhase() != GamePhase.PRE_FLOP) continue;
            if (!a.getPlayerId().equals(playerId)) continue;
            if (a.getType() == ActionType.RAISE || a.getType() == ActionType.BET) {
                return true;
            }
        }
        return false;
    }

    private static void analyzeThreeBet(List<Action> actions, String playerId, HandStatsUpdate update) {
        boolean facesOpenRaise = false;
        for (Action a : actions) {
            if (a.getPhase() != null && a.getPhase() != GamePhase.PRE_FLOP) continue;
            if ((a.getType() == ActionType.RAISE || a.getType() == ActionType.BET)
                    && !a.getPlayerId().equals(playerId)) {
                facesOpenRaise = true;
                continue;
            }
            if (facesOpenRaise && a.getPlayerId().equals(playerId)) {
                update.setThreeBetOpportunity(true);
                if (a.getType() == ActionType.RAISE || a.getType() == ActionType.BET || a.getType() == ActionType.ALL_IN) {
                    update.setThreeBet(true);
                }
                return;
            }
        }
    }

    private static void analyzeAggression(List<Action> actions, String playerId, HandStatsUpdate update) {
        for (Action a : actions) {
            GamePhase phase = a.getPhase();
            if (phase == GamePhase.PRE_FLOP) continue;
            if (!a.getPlayerId().equals(playerId)) continue;
            if (a.getType() == ActionType.RAISE || a.getType() == ActionType.BET
                    || a.getType() == ActionType.ALL_IN) {
                update.setAggressiveActions(update.getAggressiveActions() + 1);
            }
            if (a.getType() != ActionType.FOLD) {
                update.setPostFlopActions(update.getPostFlopActions() + 1);
            }
        }
    }

    private static void analyzeFoldToCbet(List<Action> actions, String playerId, HandStatsUpdate update) {
        String preflopRaiser = null;
        boolean playerOutBeforeFlop = false;

        for (Action a : actions) {
            GamePhase phase = a.getPhase();
            if (phase == null) continue;

            if (phase == GamePhase.PRE_FLOP) {
                if (a.getType() == ActionType.RAISE || a.getType() == ActionType.BET) {
                    preflopRaiser = a.getPlayerId();
                }
                if (a.getPlayerId().equals(playerId)
                        && (a.getType() == ActionType.FOLD || a.getType() == ActionType.ALL_IN)) {
                    playerOutBeforeFlop = true;
                }
            } else if (phase == GamePhase.FLOP && !playerOutBeforeFlop
                    && preflopRaiser != null && !preflopRaiser.equals(playerId)) {
                if ((a.getType() == ActionType.BET || a.getType() == ActionType.RAISE)
                        && a.getPlayerId().equals(preflopRaiser)) {
                    update.setFacesCbet(true);
                }
                if (update.isFacesCbet() && a.getPlayerId().equals(playerId)) {
                    if (a.getType() == ActionType.FOLD) {
                        update.setFoldedToCbet(true);
                    }
                    return;
                }
            }
        }
    }

    private static PlayerState findPlayer(GameState state, String playerId) {
        for (PlayerState p : state.getPlayers()) {
            if (p.getSeatId().equals(playerId)) return p;
        }
        return null;
    }

    private static boolean hasMultiplePlayersAtShowdown(GameState state) {
        int active = 0;
        for (PlayerState p : state.getPlayers()) {
            if (!p.isFolded()) active++;
        }
        return active >= 2;
    }
}
