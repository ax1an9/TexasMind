package com.texasholdem.server.room;

import com.texasholdem.common.protocol.RoomMode;
import com.texasholdem.common.protocol.SessionSummaryMessage;
import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;
import com.texasholdem.server.session.PlayerConnection;

import java.util.*;

/**
 * Legacy classic single-session mode:
 * any seated player busting to 0 chips ends the session immediately (GAME_OVER).
 * Still preserves departed players in the ledger so global chip conservation holds.
 */
public class ClassicModePolicy implements RoomModePolicy {

    @Override
    public RoomMode getMode() {
        return RoomMode.CLASSIC;
    }

    @Override
    public boolean isSeatEligibleForHand(String seatId, RoomChipLedger ledger, PlayerConnection connection) {
        return connection != null && ledger.getChips(seatId) > 0;
    }

    @Override
    public SettlementDecision evaluateAfterHand(GameState settledState,
                                                RoomChipLedger ledger,
                                                Map<String, PlayerConnection> connections) {
        List<PlayerState> newlyBusted = new ArrayList<>();
        for (PlayerState player : settledState.getPlayers()) {
            if (player.getChips() <= 0 && connections.containsKey(player.getSeatId())) {
                newlyBusted.add(player);
            }
        }
        newlyBusted.sort(Comparator.comparingInt(p -> ledger.getHandStartChips(p.getSeatId())));

        List<String> newlyEliminated = new ArrayList<>();
        for (PlayerState busted : newlyBusted) {
            if (ledger.markEliminated(busted.getSeatId())) {
                newlyEliminated.add(busted.getSeatId());
            }
        }

        boolean anySeatedBusted = !newlyBusted.isEmpty();
        if (!anySeatedBusted) {
            for (String seatId : connections.keySet()) {
                if (ledger.getChips(seatId) <= 0) {
                    anySeatedBusted = true;
                    break;
                }
            }
        }
        return new SettlementDecision(anySeatedBusted, newlyEliminated);
    }

    @Override
    public List<SessionSummaryMessage.PlayerSummary> buildSessionSummary(RoomChipLedger ledger) {
        List<RoomChipLedger.SeatLedgerEntry> seated = new ArrayList<>();
        List<RoomChipLedger.SeatLedgerEntry> departed = new ArrayList<>();
        for (RoomChipLedger.SeatLedgerEntry entry : ledger.getEntries()) {
            if (entry.isDeparted()) {
                departed.add(entry);
            } else {
                seated.add(entry);
            }
        }
        seated.sort((a, b) -> Integer.compare(b.getCurrentChips(), a.getCurrentChips()));
        departed.sort((a, b) -> Integer.compare(b.getCurrentChips(), a.getCurrentChips()));

        List<SessionSummaryMessage.PlayerSummary> summaries = new ArrayList<>();
        int rank = 1;
        for (RoomChipLedger.SeatLedgerEntry entry : seated) {
            summaries.add(toSummary(entry, rank++));
        }
        for (RoomChipLedger.SeatLedgerEntry entry : departed) {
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
                entry.getCurrentChips() <= 0
        );
        summary.setRank(rank);
        summary.setDeparted(entry.isDeparted());
        return summary;
    }
}
