# AGENTS.md — Guia para agentes e desenvolvedores

## Visão do projeto

Projeto de **estudo** de arquitetura de pagamentos. Temos dois deployables:

- **`payments-api`**: API de pagamentos em monólito modular (módulos `payments`,
  `merchants`, `ledger`, `refunds`, `webhooks`, `shared`).
- **`psp-simulator`**: simulador do provedor externo (PSP), separado para
  permitir injeção de falhas, latência e webhooks sem contaminar a API.

A borda é síncrona (REST). A partir da Fase 3, a comunicação interna será
assíncrona por eventos com transactional outbox. O objetivo é estudar
idempotência, máquina de estados, eventos, webhooks, ledger de dupla entrada,
resiliência e observabilidade — não construir um produto real.

**Regra de segurança inegociável:** nunca armazenar, logar ou trafegar número
de cartão, CVV ou dados sensíveis reais. Usamos apenas tokens simulados no
formato `tok_xxx`.

## Stack

| Camada | Tecnologia |
| --- | --- |
| Linguagem | Java 25 |
| Framework | Spring Boot 4.2.0 (Spring Framework 7) |
| Build | Maven 3.9+ |
| Banco | PostgreSQL 18 |
| Persistência | Spring Data JPA / Hibernate 7 + JdbcTemplate para idempotência |
| Migrações | Flyway 12 |
| API docs | springdoc-openapi 3.3.0 (Swagger UI) |
| Testes | JUnit 6, AssertJ, Testcontainers 2.x |
| Containers | Docker + Docker Compose (profile `core`) |
| CI | GitHub Actions |
| Futuro | Redis, RabbitMQ ou Redpanda, Resilience4j, OpenTelemetry, Prometheus, Grafana, k6 |

## Estrutura do repositório

```text
.
├── payments-api/          # monólito modular (API de pagamentos)
├── psp-simulator/         # simulador do PSP externo
├── docs/
│   ├── ARCHITECTURE.md
│   ├── DOMAIN.md
│   ├── PHASES.md
│   ├── SIMULATOR.md
│   └── adr/
├── docker-compose.yml
├── Makefile
├── .env.example
└── AGENTS.md
```

## Como subir

Pré-requisitos: JDK 25, Maven 3.9+, Docker com Compose e daemon ativo.

```bash
cp .env.example .env   # opcional: o Makefile faz isso no `make up`
make up                # docker compose --profile core up -d --build --wait
```

Serviços e health checks:

| Serviço | URL |
| --- | --- |
| `payments-api` | http://localhost:8080/actuator/health |
| `psp-simulator` | http://localhost:8081/health |
| PostgreSQL | localhost:5432 |

Outros atalhos: `make logs`, `make ps`, `make down`, `make build`, `make clean`.
O profile `core` é obrigatório: `docker compose --profile core up`.

## Como testar

```bash
make test
```

Equivale a rodar `mvn -B verify` em `payments-api/` e `psp-simulator/`. O teste
de integração sobe PostgreSQL 18 via Testcontainers, portanto **o daemon do
Docker precisa estar ativo**. Não usamos H2 nem banco em memória para simular
PostgreSQL.

Execute os testes relevantes à mudança e os necessários para os critérios
de aceite. Não remova nem desabilite testes para fazer o build passar.
Registre testes não executados e bloqueios.

## Convenções de código

- Java 25; use `record` para value objects/DTOs imutáveis, `final` por padrão e
  injeção por construtor (nunca field injection).
- Base package `com.paysim`. Código organizado **por módulo de negócio**, não
  por camada técnica global.
- Cada pacote de módulo tem um `package-info.java` que documenta sua
  responsabilidade e suas regras de dependência.
- Dinheiro sempre em **centavos** (`long`), nunca `double`/`float`. Moeda padrão
  `BRL`.
- Datas e horas em UTC (`Instant`); persistência com `timestamptz`.
- Identificadores como `UUID`.
- Erros HTTP seguem RFC 9457 (Problem Details) a partir da Fase 1.
- `Idempotency-Key` é obrigatório na criação de pagamentos a partir da Fase 1;
  mesma chave + corpo diferente é `422 idempotency_conflict`.
- Autenticação da Fase 1: `Authorization: Bearer <api_key>` nas rotas de
  pagamento e chave de admin em `/v1/admin/**`. O `merchant_id` vem do
  principal autenticado, nunca do corpo.
- Schema somente via migrações Flyway `V<N>__descricao.sql`. Nunca edite uma
  migração já aplicada; nunca use `ddl-auto`.
- Tabelas usam prefixo do módulo dono: `merchant`, `payment`
  (`payment_status_history`, `payment_idempotency_key`), `refund_`, `ledger_`,
  `webhook_`, `outbox_`.
- Testes de domínio são unitários; integrações usam Testcontainers/PostgreSQL.
  Nomes terminam em `*Test`. Use AssertJ.
- Logs estruturados e sem segredos, PII ou dados de cartão.

### Regras de dependência entre módulos

| Módulo | Pode depender de | Observações |
| --- | --- | --- |
| `shared` | nada | Tipos estáveis, sem regra de negócio de um módulo |
| `merchants` | `shared` | Fonte de verdade do comerciante |
| `payments` | `shared`, serviços públicos de `merchants` | Não acessa repositórios de `ledger`, `refunds` ou `webhooks` |
| `refunds` | `shared`, serviços públicos de `payments` | Escrituração contábil é responsabilidade do `ledger` |
| `ledger` | `shared` | Append-only; não conhece HTTP nem pagamentos |
| `webhooks` | `shared` | Consome eventos; não acessa repositórios de pagamentos |

Regras práticas:

- Nunca injete o repositório de um módulo em outro módulo.
- Integração síncrona entre módulos ocorre por serviços públicos de aplicação;
  assíncrona, por eventos de domínio (a partir da Fase 3).
- Não faça joins SQL entre tabelas de módulos diferentes.
- Referências entre módulos são lógicas, sem FK física (ex.:
  `payment.merchant_id`), preservando a independência de schema (ADR-0008).
- Idempotência é garantida pelo banco (constraint única + transação), nunca por
  `synchronized`.
- Detalhes completos em [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

## Regras de processo

1. **Fases:** siga [`docs/PHASES.md`](docs/PHASES.md). **Não avance de fase sem
   cumprir todos os critérios de aceite da fase atual.** Não antecipe
   funcionalidades de fases futuras.
2. **ADRs:** **toda decisão relevante vira ADR em `docs/adr/`** (arquitetura,
   stack, persistência, consistência, segurança, contratos etc.). Use o formato
   de `docs/adr/README.md`. ADRs aceitas não são reescritas: uma nova ADR
   substitui a anterior.
3. **Commits:** commits pequenos, com uma única intenção e mensagem clara no
   padrão Conventional Commits (`feat:`, `fix:`, `chore:`, `docs:`, `test:`,
   `ci:`). Testes relacionados entram no mesmo commit da mudança.
4. **Testes:** cubra comportamentos novos ou corrigidos quando os testes
   existentes não comprovarem o resultado. Reaproveite evidências válidas e
   evite repetir suítes sem mudanças que justifiquem nova execução.
5. **Documentação:** mudou comportamento ou decisão, atualize a documentação
   correspondente no mesmo commit.

## Definição de pronto (por mudança)

- [ ] Código alterado compila em Java 25 e testes relevantes passam.
- [ ] Integrações afetadas são validadas com Testcontainers quando necessário.
- [ ] Regras de dependência entre módulos respeitadas.
- [ ] Sem dados de cartão reais; apenas tokens `tok_...`.
- [ ] Documentação e ADR atualizados quando aplicável.
- [ ] Nenhum segredo ou `.env` versionado.

## Eficiência de tokens e delegação

- Use o plano da fase e o registro de andamento como fonte de contexto.
  Abra o `AGENTS.md`, a subtarefa atual e os arquivos diretamente afetados.
  Consulte outras referências conforme precisar confirmar um contrato,
  uma dependência ou uma decisão.
- Agrupe o trabalho em entregas coesas e verificáveis. Use `pag_luna` e
  outros agentes `gpt-6-luna` quando a delegação agregar valor. Evite
  sobreposição de contexto e delegue em paralelo apenas frentes independentes.
- Na instrução de cada agente, informe sua especialidade, a subtarefa,
  os arquivos sob sua responsabilidade, os contratos compartilhados,
  o teste esperado e o ponto de parada. Use especialistas em aplicação e
  persistência, mensageria, testes ou documentação conforme a entrega.
- Faça buscas pontuais com `rg`. Em comandos longos, preserve a saída em
  log e leia primeiro o resultado e os trechos relevantes. Antes de
  repetir um comando demorado, verifique se a execução anterior terminou.
- Registre evidências e o próximo passo no checkpoint. O agente principal
  integra e revisa as alterações uma vez por entrega e seleciona validações
  proporcionais, reutilizando resultados ainda válidos.

## Links

- [Arquitetura](docs/ARCHITECTURE.md)
- [Domínio](docs/DOMAIN.md)
- [Contrato HTTP da Fase 1](docs/API.md)
- [Simulador do PSP](docs/SIMULATOR.md)
- [Fases e critérios de aceite](docs/PHASES.md)
- [ADRs](docs/adr/README.md)
