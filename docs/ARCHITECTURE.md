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
| `payments` | Ciclo de vida do pagamento, máquina de estados, idempotência, orquestração do PSP | `payment_*`, `idempotency_*` | `shared`, serviços públicos de `merchants` |
| `merchants` | Comerciantes, credenciais e configurações comerciais | `merchant_*` | `shared` |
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
- Erros seguem RFC 9457 (Problem Details) a partir da Fase 1.
- Chamadas ao PSP têm timeout explícito e nunca ficam penduradas
  indefinidamente (Fase 2).

### Assíncrona (interna, a partir da Fase 3)

- Fato de negócio é gravado na mesma transação local que a mudança de estado
  do agregado, via **transactional outbox**.
- Um relay publica o outbox no broker (RabbitMQ ou Redpanda — decisão em ADR
  na Fase 3).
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
  módulo** (ADR-0003).
- Migrações Flyway em um único stream (`V<N>__descricao.sql`), com o nome do
  módulo no nome do arquivo para deixar a propriedade explícita.
- `BIGINT` para dinheiro em centavos; `timestamptz` para tempo; `UUID` para IDs.
- Sem `ddl-auto`; o schema é sempre reproduzível a partir das migrações.
- A Fase 0 cria apenas a migração baseline, sem tabelas de domínio.

## Topologia local

O profile `core` do Docker Compose sobe:

| Serviço | Papel |
| --- | --- |
| `postgres` | Banco único, volume nomeado, healthcheck `pg_isready` |
| `payments-api` | API, healthcheck em `/actuator/health` |
| `psp-simulator` | Simulador, healthcheck em `/health` |

O profile é obrigatório: `docker compose --profile core up`. Perfis futuros
podem adicionar Redis, broker e stack de observabilidade sem alterar o `core`.

## Atributos de qualidade

| Atributo | Como tratamos |
| --- | --- |
| **Idempotência** | Chave por comerciante + hash do payload; restrição única no banco |
| **Consistência** | Transação local + outbox; consumidores idempotentes |
| **Resiliência** | Timeouts, retries seguros e circuit breaker com Resilience4j |
| **Integridade financeira** | Máquina de estados + ledger de dupla entrada + conciliação |
| **Segurança** | Sem PAN/CVV, tokens simulados, auth e rate limit na Fase 7 |
| **Observabilidade** | Logs estruturados, métricas, traces OTel, dashboards |

## Evolução

As fases e seus critérios de aceite estão em
[`PHASES.md`](PHASES.md). A fundação (Fase 0) entrega apenas a estrutura, o
banco conectado, Flyway, health checks, testes e documentação. Nenhuma regra de
pagamento é implementada antes da Fase 1.

## Decisões registradas

- [ADR-0001 — Monólito modular e simulador de PSP separado](adr/0001-monolito-modular-e-simulador-separado.md)
- [ADR-0002 — Stack e versões da fundação](adr/0002-stack-e-versoes.md)
- [ADR-0003 — Propriedade de dados e dependências entre módulos](adr/0003-propriedade-de-dados-e-dependencias.md)
