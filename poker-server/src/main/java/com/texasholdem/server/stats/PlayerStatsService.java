package com.texasholdem.server.stats;

import com.texasholdem.core.model.*;
import com.texasholdem.server.session.PlayerConnection;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Collections;
import java.util.Map;

@Slf4j
@Service
public class PlayerStatsService {
    private final PlayerProfileRepository repository;

    public PlayerStatsService(PlayerProfileRepository repository) {
        this.repository = repository;
    }

    public void processHand(String sessionId, int handNumber, GameState state,
                            Map<String, PlayerConnection> connections) {
        processHand(sessionId, handNumber, state, connections, Collections.emptyMap());
    }

    public void processHand(String sessionId, int handNumber, GameState state,
                            Map<String, PlayerConnection> connections,
                            Map<String, Integer> startingChipsThisHand) {
        for (PlayerState player : state.getPlayers()) {
            String playerId = player.getSeatId();
            PlayerConnection conn = connections.get(playerId);
            if (conn != null && conn.isAiAgent()) continue;

            PlayerProfile profile = repository.findById(playerId).orElseGet(() -> {
                PlayerProfile p = new PlayerProfile();
                p.setId(playerId);
                p.setDisplayName(playerId);
                p.setCreatedAt(Instant.now().toString());
                return p;
            });

            int startingChips = startingChipsThisHand.getOrDefault(playerId, player.getChips());
            int chipDelta = player.getChips() - startingChips;
            StatsCalculator.HandStatsUpdate update = StatsCalculator.analyzeHand(state, playerId, chipDelta);
            String handId = sessionId + "_" + handNumber;

            // Reset currentSession window when a new session starts
            PlayerProfile.StatsWindow sessionWindow = profile.getCurrentSession();
            if (sessionId != null && !sessionId.equals(sessionWindow.getLastSessionId())) {
                sessionWindow.resetAll();
                sessionWindow.setLastSessionId(sessionId);
            }

            applyUpdate(profile.getAllTime(), update, handId, false);
            applyUpdate(profile.getRecent(), update, handId, true);
            applyUpdate(sessionWindow, update, handId, false);

            profile.setUpdatedAt(Instant.now().toString());
            repository.save(profile);
        }
    }

    void applyUpdate(PlayerProfile.StatsWindow window,
                     StatsCalculator.HandStatsUpdate update, String handId, boolean trackRingBuffer) {
        window.setHandsPlayed(window.getHandsPlayed() + 1);

        if (update.isVpip()) window.getVpip().increment();
        else window.getVpip().addOpportunity();

        if (update.isPfr()) window.getPfr().increment();
        else window.getPfr().addOpportunity();

        if (update.isThreeBetOpportunity()) {
            if (update.isThreeBet()) window.getThreeBet().increment();
            else window.getThreeBet().addOpportunity();
        }

        if (update.getPostFlopActions() > 0) {
            window.setAggressiveActions(window.getAggressiveActions() + update.getAggressiveActions());
            StatEntry af = window.getAf();
            af.setCount(window.getAggressiveActions());
            af.setOpportunities(af.getOpportunities() + update.getPostFlopActions());
            af.recalculate();
        }

        if (update.isReachedShowdown()) window.getWtsd().increment();
        else window.getWtsd().addOpportunity();

        if (update.isReachedShowdown()) {
            if (update.isWonAtShowdown()) window.getWsd().increment();
            else window.getWsd().addOpportunity();
        }

        if (update.isFacesCbet()) {
            if (update.isFoldedToCbet()) window.getFoldToCbet().increment();
            else window.getFoldToCbet().addOpportunity();
        }

        if (trackRingBuffer && window.getWindowSize() > 0) {
            window.getHandIds().add(handId);
            window.getRecords().add(PlayerProfile.HandStatRecord.from(handId, update));
            while (window.getRecords().size() > window.getWindowSize()) {
                PlayerProfile.HandStatRecord evicted = window.getRecords().remove(0);
                if (!window.getHandIds().isEmpty()) {
                    window.getHandIds().remove(0);
                }
                subtractRecord(window, evicted);
            }
        }
    }

    private void subtractRecord(PlayerProfile.StatsWindow window, PlayerProfile.HandStatRecord rec) {
        window.setHandsPlayed(Math.max(0, window.getHandsPlayed() - 1));

        if (rec.isVpip()) window.getVpip().decrement();
        else window.getVpip().removeOpportunity();

        if (rec.isPfr()) window.getPfr().decrement();
        else window.getPfr().removeOpportunity();

        if (rec.isThreeBetOpportunity()) {
            if (rec.isThreeBet()) window.getThreeBet().decrement();
            else window.getThreeBet().removeOpportunity();
        }

        if (rec.getPostFlopActions() > 0) {
            window.setAggressiveActions(Math.max(0, window.getAggressiveActions() - rec.getAggressiveActions()));
            StatEntry af = window.getAf();
            af.setCount(window.getAggressiveActions());
            af.setOpportunities(Math.max(0, af.getOpportunities() - rec.getPostFlopActions()));
            af.recalculate();
        }

        if (rec.isReachedShowdown()) window.getWtsd().decrement();
        else window.getWtsd().removeOpportunity();

        if (rec.isReachedShowdown()) {
            if (rec.isWonAtShowdown()) window.getWsd().decrement();
            else window.getWsd().removeOpportunity();
        }

        if (rec.isFacesCbet()) {
            if (rec.isFoldedToCbet()) window.getFoldToCbet().decrement();
            else window.getFoldToCbet().removeOpportunity();
        }
    }

    public PlayerProfile getProfile(String playerId) {
        return repository.findById(playerId).orElse(null);
    }
}
