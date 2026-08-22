COMPOSE := docker compose -f deploy/compose/dev.yml

.DEFAULT_GOAL := help
.PHONY: help up down ps logs nuke run test verify-env

help: ## Show this help
	@grep -E '^[a-zA-Z_-]+:.*?## .*$$' $(MAKEFILE_LIST) | awk 'BEGIN {FS = ":.*?## "}; {printf "  \033[36m%-12s\033[0m %s\n", $$1, $$2}'

verify-env: ## Verify Stage 0 toolchain (see guide 000)
	@./scripts/verify-env.sh

up: ## Start dev dependencies (PostgreSQL, Redis)
	$(COMPOSE) up -d --wait
	@echo "dev dependencies healthy"

down: ## Stop dev dependencies
	$(COMPOSE) down

ps: ## Show dev dependency status
	$(COMPOSE) ps

logs: ## Tail dev dependency logs
	$(COMPOSE) logs -f --tail=100

nuke: ## Stop and delete all dev data volumes
	$(COMPOSE) down -v

guard-app: ## Fail with guidance if app module doesn't exist yet
	@test -f app/pom.xml || { \
	  echo "app/ does not exist yet."; \
	  echo "Complete docs/guides/000-setup-environment.md first,"; \
	  echo "then guide 010 creates the application module."; \
	  exit 1; }

run: guard-app ## Run the application locally
	cd app && mvn -q spring-boot:run

test: guard-app ## Run full test suite (unit + integration)
	mvn -B verify
