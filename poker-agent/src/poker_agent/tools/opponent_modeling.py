from __future__ import annotations

import json
from collections import Counter

from pydantic import BaseModel, Field

from .base import PokerTool


class OpponentModelingInput(BaseModel):
    history: list[dict] = Field(
        default_factory=list,
        description="Action history entries, each with seat_id and action_type.",
    )
    seat_id: str | None = Field(
        default=None,
        description="Optional opponent seat_id to filter actions for a specific player.",
    )


class OpponentModelingTool(PokerTool):
    @property
    def name(self) -> str:
        return "opponent_modeling"

    @property
    def description(self) -> str:
        return "Infer coarse opponent tendencies from action history, optionally filtered by seat_id."

    @property
    def args_schema(self) -> type[BaseModel]:
        return OpponentModelingInput

    def run(self, **kwargs: object) -> str:
        history = kwargs.get("history", [])
        target_seat = kwargs.get("seat_id")
        actions = []
        for item in history:
            if not isinstance(item, dict):
                continue
            if target_seat and item.get("seat_id") != target_seat:
                continue
            action_type = str(item.get("action_type", "")).upper()
            if action_type:
                actions.append(action_type)

        if not actions:
            return json.dumps(
                {
                    "aggressive_rate": 0.0,
                    "most_common_action": "UNKNOWN",
                    "summary": "unknown",
                },
                ensure_ascii=False,
            )

        counts = Counter(actions)
        total = sum(counts.values())
        aggressive = (counts.get("BET", 0) + counts.get("RAISE", 0) + counts.get("ALL_IN", 0)) / total
        payload = {
            "aggressive_rate": round(aggressive, 3),
            "most_common_action": counts.most_common(1)[0][0],
            "summary": "aggressive" if aggressive >= 0.5 else "passive" if aggressive <= 0.25 else "balanced",
        }
        return json.dumps(payload, ensure_ascii=False)
