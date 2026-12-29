from __future__ import annotations

from collections import OrderedDict
import logging

from ..agent.react_agent import PokerReactAgent
from ..config.schema import AgentConfig
from ..models import ActionResponse, DecisionRequest

log = logging.getLogger(__name__)


class AgentRegistry:
    """Stateless registry serving PokerReactAgent inference requests (ADR-002).

    Reuses a single stateless ``PokerReactAgent`` instance across requests so
    there is no cross-room or cross-seat memory contamination, no file-lock
    corruption, and bounded active-game tracking.
    """

    def __init__(self, config: AgentConfig, max_tracked_games: int = 10_000) -> None:
        self._config = config
        self._shared_agent = PokerReactAgent(self._config)
        self._max_tracked_games = max(1, max_tracked_games)
        self._active_games: OrderedDict[str, None] = OrderedDict()

    def get_or_create(self, game_id: str) -> PokerReactAgent:
        if game_id:
            self._active_games[game_id] = None
            self._active_games.move_to_end(game_id)
            while len(self._active_games) > self._max_tracked_games:
                self._active_games.popitem(last=False)
        return self._shared_agent

    def remove(self, game_id: str) -> None:
        self._active_games.pop(game_id, None)

    def active_count(self) -> int:
        return len(self._active_games)

    async def decide(self, request: DecisionRequest) -> ActionResponse:
        agent = self.get_or_create(request.game_id)
        return await agent.decide(request)
