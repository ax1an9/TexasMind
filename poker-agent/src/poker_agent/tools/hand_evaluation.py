from __future__ import annotations

import json
from collections import Counter

from pydantic import BaseModel, Field

from ..models import Card
from .base import PokerTool


class HandEvaluationInput(BaseModel):
    hole_cards: list[dict] = Field(
        default_factory=list,
        description="Player hole cards, each as {'rank': 'ACE', 'suit': 'SPADES'}",
    )
    board: list[dict] = Field(
        default_factory=list,
        description="Community board cards, each as {'rank': 'KING', 'suit': 'HEARTS'}",
    )

_RANK_ORDER = {
    "TWO": 2,
    "THREE": 3,
    "FOUR": 4,
    "FIVE": 5,
    "SIX": 6,
    "SEVEN": 7,
    "EIGHT": 8,
    "NINE": 9,
    "TEN": 10,
    "JACK": 11,
    "QUEEN": 12,
    "KING": 13,
    "ACE": 14,
}


_RANK_ALIASES = {
    "2": "TWO", "3": "THREE", "4": "FOUR", "5": "FIVE", "6": "SIX",
    "7": "SEVEN", "8": "EIGHT", "9": "NINE", "10": "TEN", "T": "TEN",
    "J": "JACK", "Q": "QUEEN", "K": "KING", "A": "ACE",
}
_SUIT_ALIASES = {
    "S": "SPADES", "H": "HEARTS", "D": "DIAMONDS", "C": "CLUBS",
    "♠": "SPADES", "♥": "HEARTS", "♦": "DIAMONDS", "♣": "CLUBS",
}


def _parse_card(item: object) -> Card | None:
    if isinstance(item, Card):
        return item
    if isinstance(item, dict):
        raw_rank = str(item.get("rank", "")).strip().upper()
        raw_suit = str(item.get("suit", "")).strip().upper()
        rank = _RANK_ALIASES.get(raw_rank, raw_rank)
        suit = _SUIT_ALIASES.get(raw_suit, raw_suit)
        try:
            return Card.model_validate({"rank": rank, "suit": suit})
        except Exception:
            return None
    return None


class HandEvaluationTool(PokerTool):
    @property
    def name(self) -> str:
        return "hand_evaluation"

    @property
    def description(self) -> str:
        return "Estimate hand strength (0.0-1.0) and coarse win-rate signal from hole cards and board cards."

    @property
    def args_schema(self) -> type[BaseModel]:
        return HandEvaluationInput

    def run(self, **kwargs: object) -> str:
        hole_cards = [c for item in kwargs.get("hole_cards", []) if (c := _parse_card(item)) is not None]
        board = [c for item in kwargs.get("board", []) if (c := _parse_card(item)) is not None]
        strength = round(self._estimate_strength(hole_cards, board), 3)
        payload = {
            "strength": strength,
            "estimated_win_rate": round(min(0.95, 0.15 + strength * 0.78), 3),
            "summary": self._summary(strength),
        }
        return json.dumps(payload, ensure_ascii=False)

    def _estimate_strength(self, hole_cards: list[Card], board: list[Card]) -> float:
        if not hole_cards:
            return 0.0
        if not board:
            return self._preflop_strength(hole_cards)
        return self._postflop_strength(hole_cards, board)

    def _preflop_strength(self, hole_cards: list[Card]) -> float:
        if len(hole_cards) < 2:
            return 0.1
        v1 = _RANK_ORDER.get(hole_cards[0].rank.value, 2)
        v2 = _RANK_ORDER.get(hole_cards[1].rank.value, 2)
        high, low = max(v1, v2), min(v1, v2)
        suited = hole_cards[0].suit == hole_cards[1].suit
        gap = high - low

        if high == low:
            # Pocket pairs: 22 ~ 0.52, AA ~ 0.92
            return min(0.95, 0.45 + (high - 2) / 12.0 * 0.47)

        # Non-pair hands: 7-2o ~ 0.15, AKs ~ 0.76
        score = 0.08 + ((high - 2) / 12.0) * 0.30 + ((low - 2) / 12.0) * 0.18
        if suited:
            score += 0.06
        if gap == 1:
            score += 0.06
        elif gap == 2:
            score += 0.03
        if high >= 12 and low >= 10:
            score += 0.08
        return max(0.05, min(0.85, score))

    def _postflop_strength(self, hole_cards: list[Card], board: list[Card]) -> float:
        all_cards = hole_cards + board
        hole_vals = sorted((_RANK_ORDER.get(c.rank.value, 2) for c in hole_cards), reverse=True)
        all_vals = [_RANK_ORDER.get(c.rank.value, 2) for c in all_cards]
        board_counts = Counter(_RANK_ORDER.get(c.rank.value, 2) for c in board)
        all_counts = Counter(all_vals)
        suit_values: dict[str, set[int]] = {}
        for c in all_cards:
            suit_values.setdefault(c.suit.value, set()).add(_RANK_ORDER.get(c.rank.value, 2))

        is_flush = any(len(vals) >= 5 for vals in suit_values.values())
        is_straight_flush = any(
            len(vals) >= 5 and self._has_straight(vals) for vals in suit_values.values()
        )
        is_straight = self._has_straight(set(all_vals))

        # Rank multiplicities strictly improved by hole cards (avoid overrating board-only pairs)
        improved_counts = [
            (cnt, val)
            for val, cnt in all_counts.items()
            if cnt > board_counts.get(val, 0)
        ]
        improved_counts.sort(reverse=True)
        max_improved = improved_counts[0][0] if improved_counts else 1
        improved_ranks = {val for _, val in improved_counts}

        quads = [val for val, cnt in all_counts.items() if cnt >= 4]
        trips = [val for val, cnt in all_counts.items() if cnt == 3]
        pairs = [val for val, cnt in all_counts.items() if cnt == 2]
        has_full_house = len(trips) >= 2 or (len(trips) >= 1 and len(pairs) >= 1)
        total_pair_groups = sum(1 for cnt in all_counts.values() if cnt >= 2)

        if is_straight_flush:
            return 0.98
        if quads:
            return 0.95 if any(v in improved_ranks for v in quads) else 0.90
        if has_full_house:
            fh_ranks = set(trips) | set(pairs)
            return 0.90 if any(v in improved_ranks for v in fh_ranks) else 0.78
        if is_flush:
            return 0.82
        if is_straight:
            return 0.75
        if max_improved == 3:
            return 0.66
        if max_improved == 2 and total_pair_groups >= 2:
            return 0.56
        if max_improved == 2:
            pair_val = improved_counts[0][1]
            board_max = max((_RANK_ORDER.get(c.rank.value, 2) for c in board), default=2)
            # Top pair or overpair scores higher than bottom pair
            return 0.48 if pair_val >= board_max else 0.36

        # High card only
        kicker_bonus = (hole_vals[0] - 2) / 12.0 * 0.14
        return round(0.10 + kicker_bonus, 3)

    def _has_straight(self, values: set[int]) -> bool:
        if 14 in values:
            values = values | {1}
        ordered = sorted(values)
        run = 1
        for i in range(1, len(ordered)):
            if ordered[i] == ordered[i - 1] + 1:
                run += 1
                if run >= 5:
                    return True
            else:
                run = 1
        return False

    def _summary(self, strength: float) -> str:
        if strength >= 0.8:
            return "premium"
        if strength >= 0.6:
            return "strong"
        if strength >= 0.4:
            return "playable"
        return "weak"
