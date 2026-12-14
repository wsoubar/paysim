# ADR-0002 — Stack e versões da fundação

- **Status:** Aceita
- **Data:** 2026-12-14

## Contexto

O projeto é novo, usa Java 25 (LTS) e precisa de uma stack estável, atual e
com boa integração para PostgreSQL, migrações, testes de integração e
containers. A escolha precisa permitir evolução para eventos, resiliência e
observabilidade sem trocar a base.

## Decisão

| Componente | Versão | Motivo |
| --- | --- | --- |
| Java | 25 (LTS) | Requisito do projeto; suporte de longo prazo |
| Spring Boot | 4.2.0 | Última estável (nov/2026), com suporte de primeira classe a Java 25 |
| Spring Framework | 7.x | Trazido pelo Boot 4.2 |
| Maven | 3.9+ | Build simples e amplamente suportado |
| PostgreSQL | 18 | Versão estável atual; Testcontainers e Compose usam a mesma imagem |
| Flyway | 12.x | Migrações versionadas e reproduzíveis |
| Testcontainers | 2.x | Integração real com PostgreSQL, sem H2 |
| JUnit | 6.x | Padrão do Spring Boot 4.2 |

Decisões decorrentes:

- Usar os nomes novos de starters do Boot 4 (`spring-boot-starter-webmvc`,
  `spring-boot-starter-flyway`).
- Incluir `flyway-database-postgresql` explicitamente; o Flyway 12 não embute
  o suporte a PostgreSQL no core.
- Usar os artefatos e pacotes do Testcontainers 2.x
  (`org.testcontainers:testcontainers-postgresql`,
  `org.testcontainers.postgresql.PostgreSQLContainer`).
- Não usar H2 para testes de integração: o comportamento de PostgreSQL importa.

## Consequências

**Positivas**

- Base atual com suporte a Java 25 e Spring Framework 7.
- Testes de integração fiéis ao banco de produção.
- Build reprodutível via Maven e containers multi-stage.

**Negativas / riscos**

- Spring Boot 4 é uma geração nova; exemplos antigos da internet usam nomes de
  starters/pacotes diferentes.
- JUnit 6 e Testcontainers 2.x também têm APIs renomeadas em relação às
  versões anteriores.
- PostgreSQL 18 mudou o `PGDATA` da imagem oficial; o volume do Compose é
  montado em `/var/lib/postgresql`, não em `/var/lib/postgresql/data`.

## Alternativas consideradas

- **Spring Boot 3.5.x:** compatível com Java 25, mas em fim de suporte OSS e
  sem a base do Framework 7.
- **PostgreSQL 17:** estável, porém sem ganho relevante em relação ao 18 para
  este projeto.
- **H2 para testes:** mais rápido, mas não reproduz o comportamento real do
  PostgreSQL (tipos, transações, constraints).
