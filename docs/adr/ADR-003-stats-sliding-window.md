# ADR-003: Embedded Ring-Buffer Sliding Window for Player Stats

- **Status**: Accepted
- **Date**: 2026-12-11

## Context

`PlayerProfile` tracks three windows (`allTime`, `recent` 500 hands, `currentSession`), but `PlayerStatsService` only trimmed `handIds` without subtracting evicted hand contributions or resetting `currentSession` when `sessionId` changed, causing all three windows to report identical values.

## Decision

1. Store compact per-hand stat deltas (`HandStatRecord`, max 500 entries) inside `PlayerProfile.recent` as a bounded FIFO ring buffer; when the 501st hand arrives, evict the oldest record and recompute/subtract counts accurately.
2. Track `lastSessionId` on `PlayerProfile.currentSession`; when a new `sessionId` is observed, reset `currentSession` counters before applying the new hand.
3. Keep `allTime` as an unbounded incremental aggregate.

## Alternatives Considered

- **Separate MongoDB `hand_stats` collection**: Scales to arbitrary window queries, but adds cross-collection writes and aggregation queries on every hand settlement.

## Consequences

- Single-document atomic update per player per hand with accurate 500-hand sliding window and session isolation.
- Document size stays small (500 compact boolean/int records ≈ a few tens of KB).
