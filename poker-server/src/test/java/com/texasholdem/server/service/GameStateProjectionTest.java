package com.texasholdem.server.service;

import com.texasholdem.common.protocol.GameStateMessage;
import com.texasholdem.common.protocol.PlayerView;
import com.texasholdem.core.model.*;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

class GameStateProjectionTest {

    @Test
    void doesNotLeakOpponentHoleCardsOnFoldSettlement() {
        PlayerState p1 = new PlayerState("p1", 210)
                .withHoleCards(Arrays.asList(Card.of("Ah"), Card.of("As")));
        PlayerState p2 = new PlayerState("p2", 190)
                .withHoleCards(Arrays.asList(Card.of("7c"), Card.of("2d")))
                .fold();

        Action fold = new FoldAction("p2");
        fold.setPhase(GamePhase.PRE_FLOP);

        GameState settled = new GameState(GamePhase.SETTLED, Collections.emptyList(),
                Arrays.asList(p1, p2), PotInfo.empty(), Collections.singletonList(fold),
                0, -1, 0, 1, 1, Collections.emptyList(), 0, 10, 10);

        // View from p2 (the folder): must NOT see p1's hole cards
        GameStateMessage viewForP2 = GameStateProjection.toPlayerView("room_1", settled, "p2", Collections.emptyMap());
        PlayerView p1View = viewForP2.getPlayers().stream().filter(p -> p.getSeatId().equals("p1")).findFirst().orElseThrow(AssertionError::new);
        assertNull(p1View.getHoleCards());

        // Action history must preserve original PRE_FLOP phase instead of SETTLED
        assertEquals("PRE_FLOP", viewForP2.getActionHistory().get(0).getPhase());
    }

    @Test
    void revealsNonFoldedHoleCardsAtShowdown() {
        PlayerState p1 = new PlayerState("p1", 250)
                .withHoleCards(Arrays.asList(Card.of("Ah"), Card.of("As")));
        PlayerState p2 = new PlayerState("p2", 150)
                .withHoleCards(Arrays.asList(Card.of("Kh"), Card.of("Ks")));

        GameState settled = new GameState(GamePhase.SETTLED,
                Arrays.asList(Card.of("2c"), Card.of("5d"), Card.of("8s"), Card.of("Jh"), Card.of("3c")),
                Arrays.asList(p1, p2), PotInfo.empty(), Collections.emptyList(),
                0, -1, 0, 1, 4, Collections.emptyList(), 0, 10, 10);

        GameStateMessage viewForP2 = GameStateProjection.toPlayerView("room_1", settled, "p2", Collections.emptyMap());
        PlayerView p1View = viewForP2.getPlayers().stream().filter(p -> p.getSeatId().equals("p1")).findFirst().orElseThrow(AssertionError::new);
        assertNotNull(p1View.getHoleCards());
        assertEquals(2, p1View.getHoleCards().size());
    }

    @Test
    void projectsCanReopenRaiseFlagToPlayerView() {
        PlayerState capped = new PlayerState("p1", 180).withCanReopenRaise(false);
        PlayerState uncapped = new PlayerState("p2", 180).withCanReopenRaise(true);

        GameState state = new GameState(GamePhase.PRE_FLOP, Collections.emptyList(),
                Arrays.asList(capped, uncapped), PotInfo.empty(), Collections.emptyList(),
                0, 0, 30, 1, 1, Collections.emptyList(), 0, 20, 20, 20);

        GameStateMessage view = GameStateProjection.toPlayerView("room_1", state, "p1", Collections.emptyMap());
        PlayerView p1View = view.getPlayers().stream().filter(p -> p.getSeatId().equals("p1")).findFirst().orElseThrow(AssertionError::new);
        PlayerView p2View = view.getPlayers().stream().filter(p -> p.getSeatId().equals("p2")).findFirst().orElseThrow(AssertionError::new);
        assertFalse(p1View.isCanReopenRaise());
        assertTrue(p2View.isCanReopenRaise());
    }
}
