from __future__ import annotations

import logging

from ..agent.react_agent import PokerReactAgent
from ..config.schema import AgentConfig
from ..models import ActionResponse, DecisionRequest

log = logging.getLogger(__name__)


class AgentRegistry:
    """Stateless registry serving PokerReactAgent inference requests (ADR-002).

    Reuses a single stateless ``PokerReactAgent`` instance across requests so
    there is no cross-room or cross-seat memory contamination, no file-lock
    corruption, and no unbounded per-game memory growth.
    """

    def __init__(self, config: AgentConfig) -> None:
        self._config = config
        self._shared_agent = PokerReactAgent(self._config)
        self._active_games: set[str] = set()

    def get_or_create(self, game_id: str) -> PokerReactAgent:
        if game_id:
            self._active_games.add(game_id)
        return self._shared_agent

    def remove(self, game_id: str) -> None:
        self._active_games.discard(game_id)

    def active_count(self) -> int:
        return len(self._active_games)

    async def decide(self, request: DecisionRequest) -> ActionResponse:
        agent = self.get_or_create(request.game_id)
        return await agent.decide(request)
