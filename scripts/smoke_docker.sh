#!/usr/bin/env bash
set -euo pipefail

BACKEND_URL="${BACKEND_URL:-http://localhost:8080/health}"
FRONTEND_URL="${FRONTEND_URL:-http://localhost:3000}"
AGENT_ADDR="${AGENT_ADDR:-localhost:9090}"
MAX_ATTEMPTS="${MAX_ATTEMPTS:-20}"

wait_http() {
  local name="$1"
  local url="$2"
  for i in $(seq 1 "$MAX_ATTEMPTS"); do
    if curl -fsS "$url" >/dev/null 2>&1; then
      echo "[OK] $name reachable at $url"
      return 0
    fi
    sleep 1
  done
  echo "[FAIL] $name not reachable at $url after ${MAX_ATTEMPTS}s" >&2
  return 1
}

echo "=== TexasMind Docker Smoke Check ==="
docker compose ps
wait_http "Backend health" "$BACKEND_URL"
wait_http "Frontend HTTP" "$FRONTEND_URL"

(
  cd poker-agent
  uv run python - "$AGENT_ADDR" <<'PY'
import asyncio
import sys
import grpc
from poker_agent.grpc.generated import poker_agent_pb2 as pb2
from poker_agent.grpc.generated import poker_agent_pb2_grpc as pb2_grpc

addr = sys.argv[1]

async def ping() -> None:
    channel = grpc.aio.insecure_channel(addr)
    try:
        stub = pb2_grpc.PokerAgentStub(channel)
        resp = await stub.Ping(pb2.PingRequest(), timeout=5.0)
        if not resp.success:
            raise RuntimeError(f"Agent Ping returned success=False: {resp}")
        print(f"[OK] Agent gRPC Ping at {addr}: version={resp.server_version}")
    finally:
        await channel.close()

asyncio.run(ping())
PY
)

echo "=== All smoke checks PASSED ==="
