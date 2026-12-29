package com.texasholdem.server.room;

import com.texasholdem.common.protocol.RoomMode;
import com.texasholdem.common.protocol.SessionSummaryMessage;
import com.texasholdem.core.model.GameState;
import com.texasholdem.server.session.PlayerConnection;

import java.util.List;
import java.util.Map;

/**
 * Strategy interface decoupling room game-mode rules (seat eligibility, post-hand
 * elimination / game-over detection, and final session ranking) from {@link GameRoom}.
 */
public interface RoomModePolicy {

    record SettlementDecision(boolean gameOver, List<String> newlyEliminatedSeatIds) {}

    RoomMode getMode();

    default String getModeId() {
        return getMode().name();
    }

    boolean isSeatEligibleForHand(String seatId, RoomChipLedger ledger, PlayerConnection connection);

    SettlementDecision evaluateAfterHand(GameState settledState,
                                         RoomChipLedger ledger,
                                         Map<String, PlayerConnection> connections);

    List<SessionSummaryMessage.PlayerSummary> buildSessionSummary(RoomChipLedger ledger);
}
