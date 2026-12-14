COMPOSE := docker compose --profile core

.PHONY: help env up down build test logs ps clean

help:
	@echo "Atalhos disponíveis:"
	@echo "  make up     - sobe postgres, payments-api e psp-simulator (profile core) e aguarda healthy"
	@echo "  make down   - para e remove os containers do profile core"
	@echo "  make build  - compila os dois projetos Maven (sem testes)"
	@echo "  make test   - roda os testes dos dois projetos (inclui Testcontainers)"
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

logs:
	$(COMPOSE) logs -f

ps:
	$(COMPOSE) ps

clean:
	cd payments-api && mvn -B clean
	cd psp-simulator && mvn -B clean
