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


def test_all_tools_expose_langchain_args_schema_and_invoke() -> None:
    from poker_agent.tools.history_analysis import HistoryAnalysisTool
    from poker_agent.tools.opponent_modeling import OpponentModelingTool

    tools = [
        HandEvaluationTool(),
        PotOddsTool(),
        OpponentModelingTool(),
        HistoryAnalysisTool(),
    ]
    for tool in tools:
        assert tool.args_schema is not None
        lc_tool = tool.to_langchain_tool()
        assert lc_tool.args_schema is tool.args_schema

    odds_out = json.loads(PotOddsTool().to_langchain_tool().invoke({"pot": 100, "to_call": 50}))
    assert odds_out["required_equity"] == 0.333

    opp_empty = json.loads(OpponentModelingTool().to_langchain_tool().invoke({"history": []}))
    assert opp_empty["summary"] == "unknown"

    opp_filtered = json.loads(
        OpponentModelingTool().to_langchain_tool().invoke(
            {
                "seat_id": "villain",
                "history": [
                    {"seat_id": "hero", "action_type": "FOLD"},
                    {"seat_id": "villain", "action_type": "RAISE"},
                ],
            }
        )
    )
    assert opp_filtered["summary"] == "aggressive"


def test_postflop_straight_flush_requires_same_suit_and_full_house_detected() -> None:
    tool = HandEvaluationTool()
    # Non-suited straight + separate 5-card flush is a flush (0.82), NOT straight flush (0.98)
    flush_and_offsuit_straight = json.loads(
        tool.run(
            hole_cards=[
                {"rank": "A", "suit": "S"},
                {"rank": "9", "suit": "H"},
            ],
            board=[
                {"rank": "K", "suit": "S"},
                {"rank": "Q", "suit": "S"},
                {"rank": "J", "suit": "S"},
                {"rank": "T", "suit": "S"},
                {"rank": "8", "suit": "D"},
            ],
        )
    )
    # Royal flush in spades (AKQJT all spades) IS a straight flush
    assert flush_and_offsuit_straight["strength"] == 0.98

    non_sf = json.loads(
        tool.run(
            hole_cards=[
                {"rank": "9", "suit": "H"},
                {"rank": "5", "suit": "S"},
            ],
            board=[
                {"rank": "A", "suit": "S"},
                {"rank": "K", "suit": "S"},
                {"rank": "8", "suit": "S"},
                {"rank": "7", "suit": "S"},
                {"rank": "6", "suit": "D"},
            ],
        )
    )
    assert non_sf["strength"] == 0.82

    # Pocket AA on K-K-K-7-2 is a Full House (0.90)
    full_house = json.loads(
        tool.run(
            hole_cards=[{"rank": "ACE", "suit": "SPADES"}, {"rank": "ACE", "suit": "HEARTS"}],
            board=[
                {"rank": "KING", "suit": "SPADES"},
                {"rank": "KING", "suit": "HEARTS"},
                {"rank": "KING", "suit": "DIAMONDS"},
                {"rank": "SEVEN", "suit": "CLUBS"},
                {"rank": "TWO", "suit": "CLUBS"},
            ],
        )
    )
    assert full_house["strength"] == 0.90


def test_heuristic_calls_all_in_with_aces_when_short_stacked() -> None:
    from poker_agent.agent.react_agent import PokerReactAgent
    from poker_agent.config.schema import AgentConfig

    agent = PokerReactAgent(AgentConfig())
    legal = [
        LegalAction(type=ActionType.FOLD, min_amount=0, max_amount=0, is_available=True),
        LegalAction(type=ActionType.ALL_IN, min_amount=50, max_amount=50, is_available=True),
    ]
    chosen = agent._select_action(strength=0.92, required_equity=0.35, legal_actions=legal)
    assert chosen == ActionType.ALL_IN


def test_parser_accepts_all_in_variants() -> None:
    parser = LegalActionParser()
    legal = [
        LegalAction(type=ActionType.FOLD, min_amount=0, max_amount=0, is_available=True),
        LegalAction(type=ActionType.ALL_IN, min_amount=200, max_amount=200, is_available=True),
    ]
    for variant in ("Final Answer: ALL-IN", "Final Answer: ALL IN", "**Final Answer:** **ALL_IN**"):
        res = parser.parse(f"Thought: shove with nuts\n{variant}", legal)
        assert res.action_type == ActionType.ALL_IN
        assert "Final Answer" not in res.reasoning
