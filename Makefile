.PHONY: help check check-boundaries proto test-java test-python install-web test-web arena docker-up docker-down docker-smoke

help: ## Show available project commands
	@grep -E '^[a-zA-Z0-9_-]+:.*?## .*$$' $(MAKEFILE_LIST) | awk 'BEGIN {FS = ":.*?## "}; {printf "  %-20s %s\n", $$1, $$2}'

check-boundaries: ## Verify module boundaries, single .proto source, and governance docs
	python3 scripts/check_boundaries.py

proto: ## Generate Python gRPC stubs from the single authoritative .proto
	cd poker-agent && uv run python scripts/generate_proto.py

test-java: ## Build and run all Java unit tests via Maven
	mvn verify -B

test-python: ## Sync dev extras, generate proto stubs, and run Python pytest suite
	cd poker-agent && uv sync --extra dev && uv run python scripts/generate_proto.py && uv run pytest -v

install-web: ## Install exact frontend dependencies from package-lock.json
	cd poker-web && npm ci

test-web: ## Run frontend ESLint and Vite production build
	cd poker-web && npm run lint && npm run build

check: check-boundaries test-java test-python test-web ## Run full verification suite (matches CI)

ARENA_ARGS ?= --agents simple,monte_carlo,mcts,mccfr --hands 100 --seed 42 --show-traces 3
arena: ## Run headless poker-core AgentArena experiment (override ARENA_ARGS="...")
	mvn -pl poker-ai -am install -DskipTests -q -B && mvn -pl poker-ai exec:java -q -Dexec.mainClass=com.texasholdem.ai.arena.ArenaCli -Dexec.args="$(ARENA_ARGS)"

docker-up: ## Build and start all 4 services in detached mode
	docker compose up -d --build

docker-down: ## Stop and remove Docker Compose containers
	docker compose down

docker-smoke: ## Probe running Docker stack (/health, frontend :3000, gRPC Ping)
	bash scripts/smoke_docker.sh
