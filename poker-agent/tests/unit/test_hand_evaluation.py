from __future__ import annotations

import json

from poker_agent.agent.output_parser import LegalActionParser
from poker_agent.models import ActionType, Card, LegalAction, Rank, Suit
from poker_agent.tools.hand_evaluation import HandEvaluationTool
from poker_agent.tools.pot_odds import PotOddsTool


def test_preflop_aa_beats_72_offsuit() -> None:
    tool = HandEvaluationTool()
    aa = json.loads(
        tool.run(
            hole_cards=[Card(rank=Rank.ACE, suit=Suit.SPADES), Card(rank=Rank.ACE, suit=Suit.HEARTS)],
            board=[],
        )
    )
    trash = json.loads(
        tool.run(
            hole_cards=[Card(rank=Rank.SEVEN, suit=Suit.CLUBS), Card(rank=Rank.TWO, suit=Suit.DIAMONDS)],
            board=[],
        )
    )
    assert aa["strength"] >= 0.85
    assert trash["strength"] <= 0.30
    assert trash["summary"] == "weak"


def test_board_pair_does_not_inflate_air_hand() -> None:
    tool = HandEvaluationTool()
    air = json.loads(
        tool.run(
            hole_cards=[Card(rank=Rank.SEVEN, suit=Suit.CLUBS), Card(rank=Rank.TWO, suit=Suit.DIAMONDS)],
            board=[
                Card(rank=Rank.KING, suit=Suit.SPADES),
                Card(rank=Rank.KING, suit=Suit.HEARTS),
                Card(rank=Rank.TEN, suit=Suit.CLUBS),
            ],
        )
    )
    assert air["strength"] < 0.30


def test_parser_uses_last_final_answer_and_folds_safely_on_garbage() -> None:
    parser = LegalActionParser()
    legal = [
        LegalAction(type=ActionType.FOLD, min_amount=0, max_amount=0, is_available=True),
        LegalAction(type=ActionType.CALL, min_amount=50, max_amount=50, is_available=True),
        LegalAction(type=ActionType.RAISE, min_amount=100, max_amount=500, is_available=True),
    ]
    res = parser.parse(
        "Thought: initially Final Answer: CALL, wait better raise\n**Final Answer:** **RAISE** $150",
        legal,
    )
    assert res.action_type == ActionType.RAISE
    assert res.amount == 150

    fallback = parser.parse("unparseable model rambling", legal)
    assert fallback.action_type == ActionType.FOLD


def test_pot_odds_handles_negative_inputs_without_zero_division() -> None:
    tool = PotOddsTool()
    res = json.loads(tool.run(pot=-10, to_call=10))
    assert 0.0 <= res["required_equity"] <= 1.0
