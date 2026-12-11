from __future__ import annotations

from unittest.mock import AsyncMock, MagicMock, patch

import pytest

from poker_agent.config.schema import AgentConfig
from poker_agent.grpc.registry import AgentRegistry
from poker_agent.models import (
    ActionResponse,
    ActionType,
    Card,
    DecisionRequest,
    GamePhase,
    GameStateView,
    LegalAction,
    PlayerView,
    PotInfo,
    Rank,
    Suit,
)


def _make_decision_request(game_id: str = "game-1", seat_id: str = "seat-1") -> DecisionRequest:
    return DecisionRequest(
        game_id=game_id,
        game_state=GameStateView(
            phase=GamePhase.PRE_FLOP,
            board=[],
            self=PlayerView(
                seat_id=seat_id,
                chips=1000,
                hole_cards=[
                    Card(rank=Rank.ACE, suit=Suit.SPADES),
                    Card(rank=Rank.KING, suit=Suit.SPADES),
                ],
            ),
            pot=PotInfo(total_pot=30, main_pot=30),
        ),
        legal_actions=[
            LegalAction(type=ActionType.CALL, is_available=True),
            LegalAction(type=ActionType.FOLD, is_available=True),
        ],
    )


@pytest.fixture()
def config() -> AgentConfig:
    return AgentConfig()


def test_registry_shares_single_stateless_agent(config: AgentConfig) -> None:
    """ADR-002: Registry reuses a single stateless agent across games without disk I/O."""
    with patch("poker_agent.grpc.registry.PokerReactAgent") as mock_agent_cls:
        mock_instance = MagicMock()
        mock_agent_cls.return_value = mock_instance

        registry = AgentRegistry(config)
        agent_1 = registry.get_or_create("room_1:Bot_1")
        agent_2 = registry.get_or_create("room_2:Bot_2")

        assert agent_1 is mock_instance
        assert agent_2 is mock_instance
        assert mock_agent_cls.call_count == 1
        assert registry.active_count() == 2
        mock_instance.memory.load.assert_not_called()


def test_registry_remove_tracks_active_games_without_disk_io(config: AgentConfig) -> None:
    with patch("poker_agent.grpc.registry.PokerReactAgent") as mock_agent_cls:
        mock_instance = MagicMock()
        mock_agent_cls.return_value = mock_instance

        registry = AgentRegistry(config)
        registry.get_or_create("game-1")
        assert registry.active_count() == 1

        registry.remove("game-1")
        assert registry.active_count() == 0
        mock_instance.memory.save.assert_not_called()

        # Removing nonexistent game_id is a no-op
        registry.remove("does-not-exist")
        assert registry.active_count() == 0


@pytest.mark.asyncio
async def test_registry_decide_delegates_requests_to_shared_agent(config: AgentConfig) -> None:
    response_a = ActionResponse(action_type=ActionType.CALL, amount=0, reasoning="a")
    response_b = ActionResponse(action_type=ActionType.FOLD, amount=0, reasoning="b")

    with patch("poker_agent.grpc.registry.PokerReactAgent") as mock_agent_cls:
        mock_agent = MagicMock()
        mock_agent.decide = AsyncMock(side_effect=[response_a, response_b])
        mock_agent_cls.return_value = mock_agent

        registry = AgentRegistry(config)
        req_a = _make_decision_request("room_1:Bot_1", "Bot_1")
        req_b = _make_decision_request("room_1:Bot_2", "Bot_2")

        result_a = await registry.decide(req_a)
        result_b = await registry.decide(req_b)

        assert result_a is response_a
        assert result_b is response_b
        assert mock_agent.decide.await_count == 2
        mock_agent.decide.assert_any_await(req_a)
        mock_agent.decide.assert_any_await(req_b)
