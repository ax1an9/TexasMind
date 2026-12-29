package com.texasholdem.server.room;

import com.texasholdem.common.protocol.RoomMode;
import com.texasholdem.common.protocol.SessionSummaryMessage;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;
import com.texasholdem.server.session.PlayerConnection;

import java.util.*;

/**
 * Default tournament elimination mode:
 * - Fixed starting chips, no rebuy, fixed blinds.
 * - Players reaching 0 chips are marked eliminated and remain in the room as spectators
 *   while other human players are still competing.
 * - Room continues in WAITING as long as >= 2 seated players still hold positive chips
 *   and at least 1 human player remains alive (when humans are present in the room).
 * - Transitions to GAME_OVER once < 2 seated players hold positive chips, OR all human
 *   players have been eliminated (avoiding bot-only deadlocks where an eliminated human
 *   must manually advance bot hands), ranking survivors by chips followed by reverse
 *   elimination order, while preserving departed players for global zero-sum accounting.
 */
public class TournamentModePolicy implements RoomModePolicy {

    @Override
    public RoomMode getMode() {
        return RoomMode.TOURNAMENT;
    }

    @Override
    public boolean isSeatEligibleForHand(String seatId, RoomChipLedger ledger, PlayerConnection connection) {
        return connection != null && !ledger.isEliminated(seatId) && ledger.getChips(seatId) > 0;
    }

    @Override
    public SettlementDecision evaluateAfterHand(GameState settledState,
                                                RoomChipLedger ledger,
                                                Map<String, PlayerConnection> connections) {
        List<PlayerState> newlyBusted = new ArrayList<>();
        for (PlayerState player : settledState.getPlayers()) {
            if (player.getChips() <= 0 && !ledger.isEliminated(player.getSeatId())) {
                newlyBusted.add(player);
            }
        }

        // Same-hand bust tie-breaker: smaller stack at hand start busts first (lower eliminationOrder -> worse rank)
        newlyBusted.sort(Comparator.comparingInt(p -> ledger.getHandStartChips(p.getSeatId())));

        List<String> newlyEliminatedSeatIds = new ArrayList<>();
        for (PlayerState busted : newlyBusted) {
            if (ledger.markEliminated(busted.getSeatId())) {
                newlyEliminatedSeatIds.add(busted.getSeatId());
            }
        }

        int remainingSeatedWithChips = 0;
        boolean hasAnyHumanInRoom = false;
        int remainingHumansWithChips = 0;
        for (Map.Entry<String, PlayerConnection> entry : connections.entrySet()) {
            String seatId = entry.getKey();
            PlayerConnection conn = entry.getValue();
            boolean isHuman = conn != null && !conn.isAiAgent();
            if (isHuman) {
                hasAnyHumanInRoom = true;
            }
            if (!ledger.isEliminated(seatId) && ledger.getChips(seatId) > 0) {
                remainingSeatedWithChips++;
                if (isHuman) {
                    remainingHumansWithChips++;
                }
            }
        }

        boolean gameOver = remainingSeatedWithChips < 2
                || (hasAnyHumanInRoom && remainingHumansWithChips == 0);
        return new SettlementDecision(gameOver, newlyEliminatedSeatIds);
    }

    @Override
    public List<SessionSummaryMessage.PlayerSummary> buildSessionSummary(RoomChipLedger ledger) {
        List<RoomChipLedger.SeatLedgerEntry> survivors = new ArrayList<>();
        List<RoomChipLedger.SeatLedgerEntry> eliminated = new ArrayList<>();
        List<RoomChipLedger.SeatLedgerEntry> departedWithChips = new ArrayList<>();

        for (RoomChipLedger.SeatLedgerEntry entry : ledger.getEntries()) {
            if (entry.isEliminated()) {
                eliminated.add(entry);
            } else if (entry.isDeparted()) {
                departedWithChips.add(entry);
            } else {
                survivors.add(entry);
            }
        }

        survivors.sort((a, b) -> Integer.compare(b.getCurrentChips(), a.getCurrentChips()));
        eliminated.sort((a, b) -> Integer.compare(b.getEliminationOrder(), a.getEliminationOrder()));
        departedWithChips.sort((a, b) -> Integer.compare(b.getCurrentChips(), a.getCurrentChips()));

        List<SessionSummaryMessage.PlayerSummary> summaries = new ArrayList<>();
        int rank = 1;
        for (RoomChipLedger.SeatLedgerEntry entry : survivors) {
            summaries.add(toSummary(entry, rank++));
        }
        for (RoomChipLedger.SeatLedgerEntry entry : eliminated) {
            summaries.add(toSummary(entry, rank++));
        }
        for (RoomChipLedger.SeatLedgerEntry entry : departedWithChips) {
            summaries.add(toSummary(entry, 0));
        }
        return summaries;
    }

    private SessionSummaryMessage.PlayerSummary toSummary(RoomChipLedger.SeatLedgerEntry entry, int rank) {
        SessionSummaryMessage.PlayerSummary summary = new SessionSummaryMessage.PlayerSummary(
                entry.getSeatId(),
                entry.getStartingChips(),
                entry.getCurrentChips(),
                entry.getNetChange(),
                entry.isEliminated() || entry.getCurrentChips() <= 0
        );
        summary.setRank(rank);
        summary.setDeparted(entry.isDeparted());
        return summary;
    }
}
