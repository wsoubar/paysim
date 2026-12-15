# Arquitetura

## Contexto

Este projeto existe para **estudar** os problemas reais de uma plataforma de
pagamentos: idempotência, consistência, máquina de estados, eventos, webhooks,
razão contábil, resiliência e observabilidade. O escopo é deliberadamente
menor que o de um produto real, mas as fronteiras e os invariantes são tratados
com seriedade.

Não há integração com adquirente, banco ou bandeira. O provedor externo é
simulado pelo `psp-simulator`, que permite reproduzir aprovação, negação,
timeout, erro 500 e webhooks atrasados/duplicados.

## Estilo arquitetural

**Monólito modular** + **simulador de PSP como serviço separado** (ADR-0001).

```text
                    ┌──────────────────────────────────────────┐
   HTTP/REST        │              payments-api                │
 Cliente ──────────▶│  payments  merchants  refunds            │
                    │  ledger    webhooks   shared             │
                    └───────────────┬──────────────────────────┘
                                    │ JDBC
                                    ▼
                             ┌─────────────┐
                             │ PostgreSQL  │
                             └─────────────┘
                                    ▲
                                    │ HTTP (Fase 2+)
                    ┌───────────────┴──────────┐
                    │       psp-simulator      │
                    └──────────────────────────┘
```

A partir da Fase 3, o fluxo interno passa a ser assíncrono por eventos:

```text
comando → transação local (estado + outbox) → relay → broker
                                                   ├─▶ ledger
                                                   └─▶ webhooks
```

O `payments-api` continua sendo um único deployable; a separação em módulos é
de **código e dados**, não de rede. Isso mantém a transação local simples e
permite estudar consistência eventual sem impor o custo de microserviços.

## Módulos e responsabilidades

| Módulo | Responsabilidade | Dados que possui | Depende de |
| --- | --- | --- | --- |
| `payments` | Ciclo de vida do pagamento, máquina de estados, idempotência, orquestração do PSP | `payment`, `payment_status_history`, `payment_idempotency_key` | `shared`, serviços públicos de `merchants` |
| `merchants` | Comerciantes, credenciais e configurações comerciais | `merchant` | `shared` |
| `refunds` | Estornos totais/parciais e validação de limites | `refund_*` | `shared`, serviços públicos de `payments` |
| `ledger` | Lançamentos contábeis de dupla entrada, append-only | `ledger_*` | `shared` |
| `webhooks` | Assinaturas e entregas de webhooks, com retentativas | `webhook_*` | `shared` |
| `shared` | Tipos estáveis: dinheiro, IDs, relógio, erros, envelope de eventos | — | nada |

A infraestrutura de eventos (tabela `outbox_*` e relay) fica em `shared` ou em
um pacote de infraestrutura claramente identificado; ela é escrita na mesma
transação do módulo produtor. O dono lógico do evento continua sendo o módulo
que o publica.

## Regras de dependência

1. `shared` não depende de nenhum módulo.
2. Um módulo só pode depender de `shared` e dos **serviços públicos** dos
   módulos permitidos na tabela acima.
3. É proibido injetar repositórios, entidades JPA ou classes internas de outro
   módulo. A integração síncrona acontece por interfaces de aplicação.
4. É proibido fazer `JOIN` entre tabelas de módulos diferentes. Se um caso de
   uso precisa de dados de dois módulos, ele orquestra chamadas ou projeta um
   read model próprio.
5. Cada módulo escreve apenas nas suas tabelas. Acesso de leitura a dados de
   outro módulo também passa pelo serviço público, nunca pelo repositório alheio.
6. Eventos são nomeados no passado (`PaymentAuthorized`) e publicados pelo
   módulo dono do agregado.
7. As regras são documentadas nos `package-info.java` e verificadas por revisão
   nesta fase. A partir do momento em que houver código suficiente, serão
   automatizadas com ArchUnit.

## Comunicação

### Síncrona (borda)

- A API expõe REST/JSON para o cliente.
- A criação de pagamento exige `Idempotency-Key` a partir da Fase 1.
- Erros seguem RFC 9457 (Problem Details) com um código estável em `code`.
- O comerciante autentica com `Authorization: Bearer <api_key>`; o
  `merchant_id` vem do principal, nunca do body.
- Chamadas ao PSP têm timeout explícito e nunca ficam penduradas
  indefinidamente (Fase 2).

### Assíncrona (interna, a partir da Fase 3)

- Fato de negócio é gravado na mesma transação local que a mudança de estado
  do agregado, via **transactional outbox**.
- Um relay publica o outbox no Redpanda (ADR-0011).
- Entrega é **at-least-once**; consumidores são idempotentes por `event_id`.
- Não há transação distribuída nem dual write entre banco e broker.

### PSP

- Apenas `payments` (e, quando necessário, `refunds` por meio de `payments`)
  fala com o PSP.
- O PSP é sempre tratado como não confiável: pode atrasar, falhar, duplicar
  respostas ou entregar webhooks fora de ordem.
- Nenhum dado de cartão real trafega; o campo de cartão é um token `tok_...`.

## Persistência

- Um único banco PostgreSQL, schema `public`, com **prefixo de tabela por
  módulo** (ADR-0003): `merchant`, `payment`, `payment_status_history` e
  `payment_idempotency_key`.
- Migrações Flyway em um único stream (`V<N>__descricao.sql`). A V1 é apenas
  baseline; as tabelas de domínio começam na V2.
- `BIGINT` para dinheiro em centavos (ADR-0004); `timestamptz` para tempo;
  `UUID` para IDs; `jsonb` para `payment.metadata`.
- Sem `ddl-auto`; o schema é sempre reproduzível a partir das migrações.
- Não há FK entre tabelas de módulos diferentes: `payment.merchant_id` é uma
  referência lógica com índice, preservando a independência física (ADR-0008).
- A criação idempotente usa constraint única no banco e transação local
  (ADR-0005).
- O estado do pagamento usa lock otimista (`version`) e histórico append-only
  (ADR-0006).

## Topologia local

O profile `core` do Docker Compose sobe:

| Serviço | Papel |
| --- | --- |
| `postgres` | Banco único, volume nomeado, healthcheck `pg_isready` |
| `payments-api` | API, healthcheck em `/actuator/health` |
| `psp-simulator` | Simulador, healthcheck em `/health` |
| `redpanda` | Broker Kafka single-node, com volume nomeado |

O profile é obrigatório: `docker compose --profile core up`. Perfis futuros
podem adicionar Redis e stack de observabilidade.

## Atributos de qualidade

| Atributo | Como tratamos |
| --- | --- |
| **Idempotência** | Chave por comerciante + hash do payload; restrição única no banco |
| **Consistência** | Transação local + outbox; consumidores idempotentes |
| **Resiliência** | Timeouts, retries seguros e circuit breaker com Resilience4j |
| **Integridade financeira** | Máquina de estados + ledger de dupla entrada + conciliação |
| **Segurança** | Sem PAN/CVV, tokens simulados, API key com hash na Fase 1; rate limit/auditoria na Fase 7 |
| **Observabilidade** | Logs estruturados, métricas, traces OTel, dashboards |

## Evolução

As fases e seus critérios de aceite estão em [`PHASES.md`](PHASES.md). A Fase
0 entregou a estrutura, o banco conectado, Flyway, health checks, testes e
documentação. A Fase 1 implementou o núcleo de pagamentos e a Fase 2 integrou
o simulador de PSP. A 3A introduziu outbox, autorização assíncrona via
Redpanda, consumidor idempotente, DLT e varredura de pagamentos pendentes.
Webhooks e ledger seguem nas fases seguintes.

## Decisões registradas

- [ADR-0001 — Monólito modular e simulador de PSP separado](adr/0001-monolito-modular-e-simulador-separado.md)
- [ADR-0002 — Stack e versões da fundação](adr/0002-stack-e-versoes.md)
- [ADR-0003 — Propriedade de dados e dependências entre módulos](adr/0003-propriedade-de-dados-e-dependencias.md)
- [ADR-0004 — Dinheiro em centavos e limite de valor](adr/0004-dinheiro-em-centavos.md)
- [ADR-0005 — Idempotência da criação de pagamentos](adr/0005-idempotencia-da-criacao.md)
- [ADR-0006 — Máquina de estados, histórico e lock otimista](adr/0006-maquina-de-estados-e-historico.md)
- [ADR-0007 — Autenticação por API key de comerciante e bootstrap admin](adr/0007-autenticacao-por-api-key.md)
- [ADR-0008 — Integridade referencial sem FK entre módulos](adr/0008-integridade-sem-fk-entre-modulos.md)
- [ADR-0009 — Porta e adaptador HTTP do PSP (anti-corruption)](adr/0009-porta-e-adaptador-do-psp.md)
- [ADR-0010 — Política de resiliência das chamadas ao PSP](adr/0010-politica-de-resiliencia-do-psp.md)
