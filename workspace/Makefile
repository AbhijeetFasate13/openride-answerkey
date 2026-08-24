COMPOSE := docker compose -p compose -f deploy/compose/dev.yml

.DEFAULT_GOAL := help
.PHONY: help up down ps logs nuke run test verify-env replay

replay: guard-app ## Re-drive topic events through consumers: make replay TOPIC=trip.events FROM=<ISO-instant>
	@test -n "$(TOPIC)" && test -n "$(FROM)" || { \
	  echo "usage: make replay TOPIC=trip.events FROM=2026-08-24T00:00:00Z"; exit 1; }
	java -jar app/target/app-0.0.1-SNAPSHOT.jar \
	  --spring.main.web-application-type=none \
	  --spring.profiles.active=replay \
	  --spring.kafka.bootstrap-servers=$${KAFKA_BOOTSTRAP:-127.0.0.1:9092} \
	  --replay.topic=$(TOPIC) --replay.from=$(FROM)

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

seed: ## Reset dev DB then seed contracted volumes (10k users, 2k drivers, 3k vehicles, 50k trips)
	mvn -B -ntp -q -pl app -am package -DskipTests
	$(COMPOSE) down -v >/dev/null 2>&1 || true
	$(COMPOSE) up -d --wait
	java -jar app/target/app-0.0.1-SNAPSHOT.jar --seed=true --spring.main.web-application-type=none

bench-rider-id: ## Print a seeded rider id for load-test bodies
	@docker compose -f deploy/compose/dev.yml exec -T postgres psql -U openride -t -A -c \
	  "SELECT id FROM users WHERE email = 'rider0@seed.openride'"
