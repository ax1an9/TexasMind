package com.texasholdem.server.room;

import com.texasholdem.core.model.GameState;
import com.texasholdem.core.model.PlayerState;

import java.util.*;

/**
 * Per-room financial ledger tracking starting chips, current chips, elimination order,
 * and mid-session departures so session summaries strictly conserve chips (sum(netChange) == 0).
 */
public class RoomChipLedger {

    public static final class SeatLedgerEntry {
        private final String seatId;
        private final int startingChips;
        private int currentChips;
        private int handStartChips;
        private boolean eliminated;
        private int eliminationOrder;
        private boolean departed;

        SeatLedgerEntry(String seatId, int startingChips) {
            this.seatId = seatId;
            this.startingChips = startingChips;
            this.currentChips = startingChips;
            this.handStartChips = startingChips;
        }

        public String getSeatId() { return seatId; }
        public int getStartingChips() { return startingChips; }
        public int getCurrentChips() { return currentChips; }
        public int getHandStartChips() { return handStartChips; }
        public int getNetChange() { return currentChips - startingChips; }
        public boolean isEliminated() { return eliminated; }
        public int getEliminationOrder() { return eliminationOrder; }
        public boolean isDeparted() { return departed; }
    }

    private final Map<String, SeatLedgerEntry> entries = new LinkedHashMap<>();
    private final List<String> eliminationOrder = new ArrayList<>();
    private int eliminationSequence = 0;

    public void registerSeat(String seatId, int startingChips) {
        SeatLedgerEntry existing = entries.get(seatId);
        if (existing == null) {
            entries.put(seatId, new SeatLedgerEntry(seatId, startingChips));
        } else if (existing.departed) {
            existing.departed = false;
        }
    }

    public void removePreSessionSeat(String seatId) {
        entries.remove(seatId);
        eliminationOrder.remove(seatId);
    }

    public void resetForNewSession(Collection<String> activeSeatIds, int startingChips) {
        entries.clear();
        eliminationOrder.clear();
        eliminationSequence = 0;
        for (String seatId : activeSeatIds) {
            entries.put(seatId, new SeatLedgerEntry(seatId, startingChips));
        }
    }

    public void ensureSessionInitialized(Collection<String> activeSeatIds, int startingChips) {
        entries.keySet().retainAll(activeSeatIds);
        eliminationOrder.clear();
        eliminationSequence = 0;
        for (String seatId : activeSeatIds) {
            SeatLedgerEntry existing = entries.get(seatId);
            if (existing == null) {
                entries.put(seatId, new SeatLedgerEntry(seatId, startingChips));
            } else {
                existing.eliminated = false;
                existing.eliminationOrder = 0;
                existing.departed = false;
            }
        }
    }

    public void recordHandStartChips(Map<String, Integer> startingChipsThisHand) {
        for (Map.Entry<String, Integer> entry : startingChipsThisHand.entrySet()) {
            SeatLedgerEntry ledgerEntry = entries.get(entry.getKey());
            if (ledgerEntry != null) {
                ledgerEntry.handStartChips = entry.getValue();
            }
        }
    }

    public void syncAfterHand(GameState settledState) {
        if (settledState == null) {
            return;
        }
        for (PlayerState player : settledState.getPlayers()) {
            SeatLedgerEntry entry = entries.get(player.getSeatId());
            if (entry != null) {
                entry.currentChips = player.getChips();
            }
        }
    }

    public boolean markEliminated(String seatId) {
        SeatLedgerEntry entry = entries.get(seatId);
        if (entry == null || entry.eliminated) {
            return false;
        }
        entry.eliminated = true;
        entry.eliminationOrder = ++eliminationSequence;
        eliminationOrder.add(seatId);
        return true;
    }

    public void recordDeparture(String seatId) {
        SeatLedgerEntry entry = entries.get(seatId);
        if (entry != null) {
            entry.departed = true;
        }
    }

    public int getChips(String seatId) {
        SeatLedgerEntry entry = entries.get(seatId);
        return entry != null ? entry.currentChips : 0;
    }

    public int getChips(String seatId, int defaultChips) {
        SeatLedgerEntry entry = entries.get(seatId);
        return entry != null ? entry.currentChips : defaultChips;
    }

    public int getHandStartChips(String seatId) {
        SeatLedgerEntry entry = entries.get(seatId);
        return entry != null ? entry.handStartChips : 0;
    }

    public boolean isEliminated(String seatId) {
        SeatLedgerEntry entry = entries.get(seatId);
        return entry != null && entry.eliminated;
    }

    public boolean isDeparted(String seatId) {
        SeatLedgerEntry entry = entries.get(seatId);
        return entry != null && entry.departed;
    }

    public SeatLedgerEntry getEntry(String seatId) {
        return entries.get(seatId);
    }

    public Collection<SeatLedgerEntry> getEntries() {
        return Collections.unmodifiableCollection(entries.values());
    }

    public List<String> getEliminationOrder() {
        return Collections.unmodifiableList(eliminationOrder);
    }

    public int getNetSum() {
        int sum = 0;
        for (SeatLedgerEntry entry : entries.values()) {
            sum += entry.getNetChange();
        }
        return sum;
    }

    public boolean verifyGlobalZeroSum() {
        return getNetSum() == 0;
    }
}
