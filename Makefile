COMPOSE := docker compose --profile core

.PHONY: help env up down build test e2e chaos logs ps clean

help:
	@echo "Atalhos disponíveis:"
	@echo "  make up     - sobe postgres, payments-api e psp-simulator (profile core) e aguarda healthy"
	@echo "  make down   - para e remove os containers do profile core"
	@echo "  make build  - compila os dois projetos Maven (sem testes)"
	@echo "  make test   - roda os testes dos dois projetos (inclui Testcontainers)"
	@echo "  make e2e    - sobe o stack e exercita os cenários do PSP via curl (requer jq)"
	@echo "  make chaos  - pausa/restaura Redpanda e valida convergência de autorizações (requer curl, jq e Docker)"
	@echo "  make logs   - acompanha os logs dos containers"
	@echo "  make ps     - mostra o status dos containers"
	@echo "  make clean  - limpa os builds Maven"

env:
	@test -f .env || cp .env.example .env

up: env
	$(COMPOSE) up -d --build --wait

down:
	$(COMPOSE) down

build:
	cd payments-api && mvn -B -DskipTests package
	cd psp-simulator && mvn -B -DskipTests package

test:
	cd payments-api && mvn -B verify
	cd psp-simulator && mvn -B verify

e2e: up
	$(COMPOSE) restart payments-api psp-simulator
	./scripts/e2e.sh

chaos: up
	./scripts/chaos.sh

logs:
	$(COMPOSE) logs -f

ps:
	$(COMPOSE) ps

clean:
	cd payments-api && mvn -B clean
	cd psp-simulator && mvn -B clean
