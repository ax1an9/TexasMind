# ADR-006: Lightweight Session-Token Auth and File-Backed Hand Replay

- **Status**: Accepted
- **Date**: 2026-12-11

## Context

Previously, `UserInterceptor` trusted any raw `userId` STOMP header without authentication (allowing nickname spoofing and duplicate sessions), page reloads lost login state, and `ReplayRecorder` wrote `hand-*.json` files to `data/replays/` with no read API, no session metadata persistence, and no frontend viewer.

## Decision

1. **Lightweight Session-Token Authentication (`AuthService` + `AuthController`)**:
   - Issue opaque cryptographically random tokens via `POST /api/auth/login`, verify via `GET /api/auth/me`, and revoke via `POST /api/auth/logout`.
   - Reject duplicate logins when the target nickname is currently online in another WebSocket session (`409 Conflict`), while allowing the same browser holding a valid token to refresh seamlessly.
   - Enforce token verification uniformly on both STOMP `CONNECT` (`UserInterceptor`) and REST APIs (`/api/replays/*`).
2. **REST + File-Backed Hand Replay (`ReplayStore` + `ReplayController` + `Replay.jsx`)**:
   - Keep `FileReplayStore` behind the `ReplayStore` interface (allowing future swap to `MongoReplayStore`), persist `session.json` alongside enriched `hand-NNN.json` (with `startingChips`, `finalChips`, `chipChanges`, `winnerSeatId`, `winnerHandRank`), and validate `sessionId` strictly against `^[a-zA-Z0-9_-]{1,80}$` to prevent path traversal.
   - Mount `replay-data:/app/data` on the `backend` container and proxy `/api/` in `nginx.conf` and `vite.config.js`.
   - Reconstruct per-step replay states client-side from the settled `HandRecord` action timeline with both God View and Self-Only View toggles.

## Alternatives Considered

- **Spring Security + JWT + User DB**: Heavy dependency and schema footprint for a casual/demo multiplayer table; easy to migrate later behind `AuthService`.
- **Migrating replays to MongoDB immediately**: Unnecessary migration cost while single-node file storage works cleanly behind `ReplayStore`.
- **Storing full `GameState` snapshots per action**: ~10x larger replay files without meaningful UX benefit for step-by-step playback.

## Consequences

- Prevents trivial nickname spoofing across STOMP and REST and keeps browser refreshes logged in via `localStorage`.
- Unlocks complete post-hand review UI while preserving live hole-card privacy (only settled hands are persisted and queryable).

## Follow-up Hardening (2026-12-12)

- **Participant Isolation**: Enforced session-level and per-hand participant checks on all `/api/replays/*` endpoints (returning `403 Forbidden` to non-participants) and merged mid-session joiners into `GameSessionRecord.players`.
- **On-Demand AI Coach Analysis**: Added `GET /api/replays/sessions/{sessionId}/hands/{handNumber}/analyze` backed by `HandAnalysisService` (reconstructing seat order from `holeCards`, sanitizing via `GameStateSanitizer`, locked to caller's own seat, bounded by LRU cache + concurrency semaphore).
- **Known Trade-off**: Because authentication remains nickname-only without passwords for demo usability, an offline nickname can be reclaimed by another browser; production deployments should add password/PIN verification behind `AuthService`.
