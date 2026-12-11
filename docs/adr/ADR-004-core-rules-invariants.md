# ADR-004: Core Texas Hold'em Rules Invariants & Scope

- **Status**: Accepted
- **Date**: 2026-12-11

## Context

`poker-core` had several rule-correctness gaps: side pots formed solely by folded players vanished at showdown (violating chip conservation), `BET`/`RAISE` lacked minimum raise validation, short-stack blinds or multi-way all-ins with <=1 remaining active player caused invalid turn states, and `GameStateProjection` leaked hole cards on fold settlements.

## Decision

Enforce core fairness and safety invariants in `poker-core` and `GameStateProjection`:
1. **Chip conservation**: `PotInfo.fromPlayers` builds side-pot thresholds only from non-folded players; folded players' dead money flows into pots eligible for active contenders (never dropped).
2. **Minimum bet/raise**: Track `minRaiseIncrement` (initialized to `bigBlind`) in `GameState`; non-all-in `BET` must be `>= bigBlind` and `RAISE` must be `>= currentBet + minRaiseIncrement`.
3. **Auto run-out**: When `<= 1` non-folded, non-all-in player remains (e.g., all-in confrontation) and betting is matched, automatically deal remaining streets to showdown.
4. **Showdown-only card reveal**: Expose opponents' hole cards only when `>= 2` non-folded players reach `SHOWDOWN`/`SETTLED`.

## Alternatives Considered

- **Full WSOP tournament ruleset** (incomplete all-in raise reopening restrictions, dead blinds, odd-chip distribution from SB clockwise): Deferred to keep `GameEngine` compact and easy to reason about.

## Consequences

- Guarantees chip conservation, prevents soft-locks on all-ins, and eliminates fold-win hole-card leaks.
