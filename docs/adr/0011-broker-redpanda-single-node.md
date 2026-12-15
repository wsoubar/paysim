# ADR-0011 — Broker de eventos: Redpanda single-node com Spring Kafka

- **Status:** Aceita
- **Data:** 2026-12-14

## Contexto

A Fase 3A introduz comunicação interna assíncrona por eventos: o relay do
outbox publica eventos de resultado (1.3), um worker consome comandos de
autorização (etapa 2) e consumidores futuros anexam efeitos locais de forma
idempotente (etapa 3). É preciso escolher um broker que:

- preserve a **ordem por pagamento** (não entre pagamentos diferentes);
- suporte entrega **at-least-once** com confirmação do produtor antes de o
  relay marcar o evento como publicado;
- rode localmente com o mínimo de peças operacionais em um projeto de
  estudo com um único deployable (`payments-api`) e PostgreSQL;
- seja compatível com o stack atual (Java 25, Spring Boot 4.2.0).

`docs/ARCHITECTURE.md` deixou a escolha (RabbitMQ ou Redpanda) para esta
fase. A compatibilidade foi verificada antes da adoção: o Spring Boot 4.2.0
gerencia `spring-kafka` 4.2.0 e `kafka-clients` 4.4.0, e o
`spring-boot-starter-kafka` 4.2.0 resolve normalmente no build. A imagem
`redpandadata/redpanda:v26.3.2` foi inspecionada: o broker sobe via
`rpk redpanda start`, o modo de desenvolvimento local é
`--mode=dev-container` e o `rpk cluster health` sai com código 10 quando o
cluster está unhealthy (útil como healthcheck).

## Decisão

- **Broker:** Redpanda **single-node**, imagem pinada
  `redpandadata/redpanda:v26.3.2`, no profile `core` do Docker Compose,
  iniciado com `--mode=dev-container` (desliga verificações de sistema e
  fsync para subir barato em ambiente de estudo; não é uma configuração de
  produção). Healthcheck via `rpk cluster health`; dados em volume nomeado
  `redpanda-data`.
- **Listeners:** dois listeners PLAINTEXT sem autenticação, restritos à
  rede local de estudo:
  - `INTERNAL://0.0.0.0:29092`, anunciado como `redpanda:29092` — usado pelo
    `payments-api` dentro da rede do Compose
    (`KAFKA_BOOTSTRAP_SERVERS=redpanda:29092`);
  - `EXTERNAL://0.0.0.0:9092`, anunciado como `localhost:9092` e publicado
    apenas em loopback (`127.0.0.1:${REDPANDA_KAFKA_PORT:-9092}`) — usado
    por ferramentas no host.

  `REDPANDA_PROTECTED_MODE=false` é definido apenas nesse broker local para
  aceitar os clientes PLAINTEXT da rede de estudo.
- **Cliente:** Spring Kafka via `spring-boot-starter-kafka` (versões
  gerenciadas pelo Spring Boot 4.2.0: Spring Kafka 4.2.0, Kafka clients
  4.4.0). `bootstrap-servers` vem de `KAFKA_BOOTSTRAP_SERVERS` (padrão
  `localhost:9092` fora do Compose). Serializadores String no produtor e
  desserializadores String no consumidor já ficam configurados; `acks=all`
  e produtor idempotente são definidos na 1.3, junto do relay.
- **Tópicos como código:** os tópicos são declarados como beans `NewTopic`
  em `PaymentKafkaTopicsConfiguration` e criados na subida da aplicação
  pelo `KafkaAdmin` (`spring.kafka.admin.auto-create=true`; no perfil de
  teste, `false`, pois os testes não sobem broker):
  - `payments.authorization-requests` — comandos de autorização para o
    worker (etapa 2);
  - `payments.events` — eventos de resultado publicados pelo relay a
    partir do outbox (1.3).

  Ambos com **3 partições** e **fator de replicação 1** (broker único).
- **Chave da mensagem:** `payment_id` como string, nos dois tópicos,
  sempre. Mensagens do mesmo pagamento caem na mesma partição e preservam
  a ordem de chegada ao broker; não há ordenação global entre pagamentos.

## Consequências

- Um único binário substitui broker + ZooKeeper/KRaft, mantendo API
  Kafka: o estudo exercita offsets, partições, chaves e confirmações sem
  operar três sistemas.
- A definição dos tópicos vive na aplicação (revisável em PR) em vez de em
  script paralelo que pode divergir do código.
- Single-node com replicação 1 e `dev-container` **não** oferece alta
  disponibilidade nem durabilidade equivalente à de produção: uma queda do
  container pode perder mensagens ainda não processadas (o outbox no
  PostgreSQL continua sendo a fonte de verdade do relay na 1.3).
- PLAINTEXT sem autenticação e `protected_mode` desligado valem somente
  para a rede local de estudo; qualquer exposição do broker exige desenho
  de segurança novo (ADR).
- Na subida fora do Compose, a aplicação tenta criar os tópicos no broker
  configurado; sem broker acessível, os testes usam
  `auto-create=false` e o erro não derruba o contexto (comportamento padrão
  do `KafkaAdmin` quando `fatalIfBrokerNotAvailable=false`).
- Aumentar partições depois é possível; reduzir não. Três partições bastam
  para o estudo de paralelismo por chave sem multiplicar partições vazias.

## Alternativas consideradas

- **RabbitMQ:** filas e roteamento ricos, mas o modelo de log particionado
  com offsets e confirmação por produtor casa melhor com relay de outbox,
  replay por chave e o estudo de ordem por pagamento previstos no plano.
  Exigiria outro cliente e outra semântica de entrega.
- **Apache Kafka (KRaft) oficial em container:** mesma API, porém mais
  peças e memória para o mesmo estudo local; o Redpanda entrega o
  subconjunto necessário em um binário.
- **Broker gerenciado em nuvem:** custo, dependência externa e irreprodutibilidade
  local do ambiente de estudo/CI.
- **Criar tópicos por script/init container:** separa a definição dos
  tópicos do código que produz e consome, criando duas fontes de verdade;
  os beans `NewTopic` são declarados onde o módulo de pagamentos já vive.
- **Fator de replicação 3:** impossível em single-node; seria a escolha
  para um cluster real, não para este ambiente.
