# ADR-005: Single-Source Protobuf & Container Build-Time Generation

- **Status**: Accepted
- **Date**: 2026-12-11

## Context

`poker_agent.proto` was duplicated in `poker-common/src/main/proto/` and `poker-agent/proto/`. Furthermore, `.dockerignore` excluded `**/target/` while `poker-server/Dockerfile` passed `-Dprotobuf.skip=true`, and `poker-agent/Dockerfile` neither generated Python proto stubs nor provided the referenced `config/default.yaml`, causing clean Docker builds/runs to fail.

## Decision

1. Keep `poker-common/src/main/proto/poker_agent.proto` as the **single authoritative `.proto` file** and remove the duplicate copy in `poker-agent/proto/`.
2. Generate Java and Python gRPC stubs during build time (Maven `protobuf-maven-plugin` without `-Dprotobuf.skip=true`; Python `scripts/generate_proto.py` in `poker-agent/Dockerfile` using repo root as Docker build context).
3. Add a lightweight `GET /health` endpoint in `poker-server` so `poker-web/docker-entrypoint.sh` checks a real 200 OK health endpoint instead of polling `/` (404).

## Alternatives Considered

- **Commit generated Java/Python stubs to Git**: Faster container build, but high risk of contract drift when `.proto` is updated without regenerating both languages.

## Consequences

- Single source of truth for gRPC schema; clean Docker builds work out of the box.
- `docker-compose.yml` uses repo root `.` as build context for `agent` (same as `backend`).
