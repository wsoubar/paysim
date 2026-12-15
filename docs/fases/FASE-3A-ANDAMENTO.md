# Andamento da Fase 3A

- Estado atual — **Fase 3A concluída**. Fase 3B pendente.
- Base da 3.3 — commit `71d58dc` em `main`, fechamento da 3.2.
- Próximo passo — planejar a Fase 3B de webhooks.
- Validações da retomada — 1.4 validada: `docs/EVENTS.md` publicado a partir
  do código e conferido contra envelopes reais; `make e2e` reexecutado com
  Redpanda e relay no Compose, **9/9 cenários, E2E OK**; os cinco tipos de
  evento implementados foram publicados (`attempts=1`, nenhum não
  publicado) e a ordem por pagamento foi confirmada nos offsets. Pré-
  checagem da 1.2 aprovada: nenhuma rota ativa leva a
  `SETTLED`/`REFUNDED` (ver checkpoint).

| Etapa | Estado | Evidência |
| --- | --- | --- |
| 0. Conferir a base | Concluída | 0.1 `make test` verde (146+18); 0.2 `make e2e` 9/9; 0.3 mapeada (ver checkpoint). |
| 1. Outbox e broker | Concluída | 1.1: `V7__outbox_event` e eventos na tx das transições, com commit/rollback verdes. 1.2: Redpanda v26.3.2 no `core`, Spring Kafka, tópicos (3 partições, RF1, chave `payment_id`), ADR-0011. 1.3: relay em lotes (cabeça por pagamento + lease V8), `acks=all`/idempotente, `published_at` só após ACK, com testes de recuperação e concorrência. 1.4: `docs/EVENTS.md` com envelope/tópicos/chave/versionamento/gatilhos/garantias, conferido no JSON real; `make e2e` 9/9 e eventos publicados (ver checkpoint). |
| 2. Autorização assíncrona | Concluída | 2.1 e 2.2 validadas com PostgreSQL e Redpanda. 2.3 atualizou OpenAPI, documentação e E2E. |
| 3. Duplicatas, falhas e conciliação | Concluída | 3.1, 3.2 e 3.3 validadas com PostgreSQL e Redpanda. |
| 4. Recuperação integrada e revisão | Concluída | Chaos, revisão, correção de concorrência e validações executadas. |

## Último checkpoint

Preencha ou atualize antes de editar e depois de cada avanço verificável.
Registre o último comando concluído e o próximo comando independente.

- Revisão 4.2 — o código e os testes existentes cobrem gravação atômica,
  reentrega depois do commit, rollback depois da chamada ao PSP, DLT e
  varredura. `make test` e `make e2e` passaram na 3.3 e o `make chaos`
  passou na 4.1. O chaos pausou o broker antes da criação do lote. Não
  demonstrou interrupção durante publicação nem retries nessa execução.
- Revisão da corrida de cancelamento — corrigida em ADR-0012: pagamento
  `PENDING` sem referência no PSP responde `409 authorization_in_progress`
  sem consumir a chave de idempotência; o cliente pode repetir a mesma chave
  após a autorização ser resolvida. Teste sincronizado cobre autorização em
  voo, falha local após sucesso externo, reentrega com chave PSP estável e
  cancelamento posterior.
- Validação após a correção — `make test` passou com 171 testes da API e
  18 do simulador; `make e2e` passou nos 10 cenários. As ADRs 0012 e 0013
  registram as decisões. O caso pendente sem registro no PSP permanece não
  cancelável até futura decisão.

- Subtarefa e estado — **4.1 concluída**. `make chaos` chama
  `scripts/chaos.sh`, que cria lote isolado de seis pagamentos, pausa
  Redpanda antes da publicação dos comandos, confirma que o simulador não
  recebeu chamadas durante a indisponibilidade, retoma o broker e aguarda
  todos os pagamentos convergirem para `AUTHORIZED`.
- Segurança do cenário — nenhum reset do banco, simulador ou volumes. O
  script cria comerciante e pagamentos novos identificados por execução;
  o `trap` restaura Redpanda também em falha ou interrupção.
- Evidência — primeira execução escalonada detectou incompatibilidade de
  nomes JSON (o simulador publica `idempotency_key`/`psp_reference` em
  snake_case); corrigida a verificação. A execução final de `make chaos`
  pausou e retomou Redpanda e concluiu `CHAOS OK: 6/6 pagamentos AUTHORIZED`.
  Na execução final, cada pagamento teve uma chamada registrada; a validação
  distingue número de chamadas, chaves idempotentes distintas e
  `psp_reference` efetivas distintas para reconhecer retries sem contar uma
  autorização repetida. Consulta direta
  `/psp/v1/authorizations/by-reference/{paymentId}` confirmou cada autorização.
  `bash -n scripts/chaos.sh` e `git diff --check` passaram. O JSON do simulador
  usa o campo `status` para o HTTP status; o script consulta esse nome real.
- Próxima ação — aguardar autorização para a revisão 4.2; não iniciada.

- Subtarefa e estado — **3.3 concluída**. A varredura percorre pagamentos
  `PENDING` antigos em lotes e reaproveita a conciliação administrativa.
  O índice V10 atende à seleção por status, data e ID. A consulta ao PSP
  roda fora de transação; uma consulta que encontre versão alterada retorna
  o estado local atual sem aplicar o resultado atrasado.
- Compatibilidade — a conciliação manual continua atendendo pagamentos
  `AUTHORIZED`. Se um pagamento legado estiver sem referência e o PSP
  confirmar a autorização, a API preenche a referência sem emitir outra
  transição. Uma captura indeterminada cujo snapshot segue `AUTHORIZED`
  mantém o estado e não emite evento de captura.
- Validação — `make test` passou com **170 testes da API e 18 do
  simulador**, sem falhas, erros ou testes pulados. A suíte de conciliação
  cobre retomada de pendentes, lotes sem bloqueio por pagamento sem
  registro no PSP, snapshots `CAPTURED` e `CANCELED`, corrida entre
  varredura, worker e chamada administrativa, captura incerta e reparo de
  referência legada. `make e2e` passou nos **10 cenários**.
- Revisão posterior — a corrida de cancelamento local com autorização em voo
  foi coberta pela ADR-0012 e pelo teste sincronizado em
  `PaymentPspFailureRecoveryIntegrationTest`; o cancelamento aguarda a
  resolução e a chamada pode ser repetida com a mesma chave.

## Evidência da subtarefa 3.2

- Subtarefa e estado — **3.2 concluída**. O consumidor envia envelopes
  inválidos imediatamente para `payments.authorization-requests.DLT`.
  Falhas operacionais e resultados indeterminados têm duas retentativas
  por padrão, com backoff de 100 ms e 200 ms. Caso se esgotem, a DLT
  preserva a partição original e o offset avança após confirmação do envio.
- Validação — `mvn -B clean verify` em `payments-api/` e `mvn -B verify`
  em `psp-simulator/` passaram com **164 + 18 testes**, sem falhas, erros
  ou testes pulados. Com Redpanda real, a mensagem inválida foi para a DLT e
  a seguinte na mesma partição foi processada. O comando indeterminado
  chegou à DLT após três tentativas e manteve o pagamento `PENDING`,
  sem marcador de processamento. `make e2e` passou nos **10 cenários**.
  A primeira execução incremental perdeu uma classe gerada de teste; a
  recompilação limpa resolveu o problema.
- Próxima ação — aguardar a 3.3. A conciliação administrativa continua
  disponível para pagamentos com resultado indeterminado.

## Evidência da subtarefa 3.1

- Subtarefa e estado — **3.1 concluída**. A migração V9 cria
  `payment_processed_event`. O consumidor grava `(consumer, event_id)`
  junto do resultado, do histórico e do evento de saída. Duplicatas após
  commit pulam o PSP. Reentregas após falha usam a chave original.
- Resultado indeterminado — o comando segue sem marcador. Uma recusa
  técnica em tentativa seguinte, inclusive circuito aberto, preserva
  `PENDING` quando uma tentativa anterior foi incerta.
- Limite atual — o listener registra offsets por mensagem após sucesso.
  Erros seguem para o tratamento padrão do Spring Kafka. A política
  explícita de backoff, recuperação e DLT pertence à 3.2.
- Validação — `make test` passou com **162 testes da API e 18 do
  simulador**, sem falhas, erros ou testes pulados. O teste com Redpanda
  confirmou o offset após reentrega e uma única chamada ao PSP. O teste
  focado passou após injetar falha logo depois da inserção do marcador e
  validar o rollback do marcador e do evento de saída. `make e2e` passou
  nos **10 cenários**.

## Evidência da subtarefa 2.3

- Subtarefa e estado — **2.3 concluída**. Contrato REST, OpenAPI, exemplos e
  roteiro E2E atualizados para `202`, `Location`, replay e consultas com
  prazo. O E2E cobre cancelamento com resultado desconhecido e conciliação.
- Validação — `bash -n scripts/e2e.sh` e `git diff --check` passaram.
  `make e2e` passou nos **10 cenários**. `make test` passou com
  **162 testes da API e 18 do simulador**, sem falhas, erros ou testes
  pulados. As validações finais foram realizadas em série. O Redpanda
  descartável do Testcontainers havia falhado ao subir enquanto o
  Redpanda do Compose estava ativo por limite AIO do host.
- Próxima ação — aguardar instrução para a 3.1. A etapa 3 trata a
  deduplicação de mensagens, retentativas, DLT e varredura.

## Evidência da subtarefa 2.2

- Subtarefa e estado — **2.2 concluída**. A criação grava reserva,
  pagamento, histórico, comando e resposta na mesma transação. O relay
  publica o comando em `payments.authorization-requests`, e o listener
  aciona o worker. O POST retorna `202` com `Location`. Replays novos
  preservam a resposta e a localização. Respostas legadas armazenadas
  continuam sendo devolvidas com o status e o corpo originais.
- Validação — `make test` executou **161 testes da API e 18 do simulador**,
  sem falhas, erros ou testes pulados. O teste com Redpanda provou o caminho
  do POST ao worker. O teste L2 injetou falha na transação do worker,
  comprovou que o replay não fez nova chamada ao PSP e que reprocessar o
  comando usa o mesmo pagamento e a mesma chave no PSP.
- A corrida entre worker, cancelamento e conciliação ainda requer teste
  dedicado na etapa 3.

## Evidência da subtarefa 2.1

- Subtarefa e estado — **2.1 concluída**. Preparado `authorizePending(UUID)`
  em `PaymentApplicationService`: leitura inicial para filtrar estados que
  não são `PENDING`, chamada ao gateway antes da transação e releitura do
  estado dentro da transação antes de aplicar resultado. O caminho síncrono
  usa a mesma aplicação de resultados para evitar duplicação de regras.
- Arquivos tocados — `PaymentApplicationService.java`,
  `PaymentAuthorizationWorkerIntegrationTest.java` e este registro.
- Evidência — `mvn -B -DskipTests compile` em `payments-api/`: BUILD SUCCESS;
  `mvn -B -Dtest=PaymentPspFailureRecoveryIntegrationTest test` passou
  (2 testes); `mvn -B -Dtest=PaymentAuthorizationWorkerIntegrationTest test`
  passou (2 testes, 0 falhas/erros/skips, PostgreSQL 18 via Testcontainers).
  Os novos testes verificam chamada ao PSP sem transação ativa, chave
  `auth-{paymentId}`, aplicação com um único histórico/evento e `UNKNOWN`
  sem transição nem evento falso; a reentrega sequencial após autorização
  não chama o gateway novamente. `git diff --check` passou.
- Validação da revisão — `make test` passou com 158 testes da API e 18 do
  simulador, sem falhas, erros ou testes pulados.
- Entrada concreta pronta — `PaymentApplicationService.authorizePending(UUID)`
  é a entrada de aplicação que a futura etapa 2.2 pode invocar ao consumir
  `payments.authorization-requests`; a emissão do comando e o listener Kafka
  continuam fora desta subtarefa. Não há ainda teste de corrida concorrente;
  o estado é revalidado dentro da transação após a resposta externa. Retry,
  DLT e deduplicação de mensagens ficam para a etapa 3.
- Próxima ação — aguardar instrução para a 2.2.

## Evidências das etapas anteriores

- Subtarefa e estado — **1.4 concluída**: `docs/EVENTS.md` criado com base no
  código e nos testes, documentando os tópicos, a chave `payment_id`, o
  envelope, o versionamento (`schema_version`), os gatilhos dos cinco
  eventos, as garantias de entrega e ordenação, a expiração do lease e a
  republicação após ACK sem marcação. `payment.authorization_requested` e o
  consumo idempotente estão marcados como planejados (etapas 2 e 3). Nomes
  de campos conferidos no JSON real publicado, inclusive o campo de versão.
  Sem mudança de contrato HTTP, sem alteração de código e sem commits.
  Stack encerrado com `make down` após o e2e (volumes preservados).
- Arquivos tocados — `docs/EVENTS.md` (novo); `docs/DOMAIN.md` (seção de
  eventos e descrição do `OutboxEvent` atualizadas para apontar para
  `EVENTS.md` e refletir `schema_version`/colunas reais); este registro.
  As subtarefas 1.1–1.3 seguem no working tree, sem commit.
- Comando, resultado e evidência —
  - Validação adicional: uma segunda execução do `make e2e` também
    retornou código 0 com os nove cenários aprovados; o circuit breaker
    aberto respondeu em 61 ms. A leitura de uma mensagem de
    `payments.events` via `rpk` confirmou `schema_version: 1` e igualdade
    entre a chave Kafka, `aggregate_id` e `data.payment_id`.
  - Conteúdo do doc: tabela dos tópicos (`payments.events` implementado;
    `payments.authorization-requests` planejado, 3 partições, RF1, chave
    `payment_id`), campos do envelope e de `data`, exemplo real de
    `payment.authorized`, tabela de gatilhos, seção de gravação/entrega
    (outbox na mesma tx, claim `FOR UPDATE SKIP LOCKED`, `acks=all`,
    produtor idempotente, ACK com prazo), expiração do lease (`PT30S`;
    `PT10S` em teste), janela de republicação após ACK sem marcação
    (at-least-once; dedup por `event_id` na etapa 3) e regras de
    versionamento.
  - Conferência no JSON real: o e2e publicou envelopes com as chaves de
    topo `event_id`, `event_type`, `aggregate_type`, `aggregate_id`,
    `occurred_at`, `schema_version` e `data`; em `data`, `payment_id`,
    `merchant_id`, `status`, `previous_status`, `amount_cents`, `currency`,
    `psp_reference`, `decline_code` e `reason`. O campo de versão é
    **`schema_version` (`1`)** no JSON; a coluna do banco é
    `outbox_event.envelope_version`. `psp_reference` e `decline_code` são os
    únicos campos anuláveis observados. A ordem das chaves varia porque o
    `payload` é `jsonb`; consumidores devem acessar por nome.
  - `make e2e` (log `/tmp/opencode/make-e2e-3a-1.4.log`): **9/9 cenários,
    “E2E OK: todos os cenários da Fase 2 passaram”**, com o stack do
    Compose contendo Redpanda e o relay do outbox. O e2e em si não afirma o
    broker; a validação de eventos foi feita em seguida com `psql` e
    `rpk topic consume`.
  - Eventos reais no broker: os cinco tipos implementados
    (`payment.authorized`, `payment.declined`, `payment.failed`,
    `payment.captured`, `payment.canceled`) foram consumidos de
    `payments.events` (log bruto `/tmp/opencode/events-raw-1.4.log`). No
    banco, **0 eventos não publicados** e todos os publicados com
    `attempts=1`.
  - Ordem por pagamento no broker real: `e43ae520-…` teve
    `payment.authorized` na partição 2, offset 1, e `payment.captured` na
    partição 2, offset 2; `85af760f-…` teve `payment.authorized` na
    partição 0, offset 0, e `payment.canceled` na partição 0, offset 1 —
    mesma partição por `payment_id` e ordem de gravação preservada.
  - `make test` não foi reexecutado nesta subtarefa (mudança somente de
    documentação); o último resultado segue **156 + 18, zero skipped**
    (log `/tmp/opencode/make-test-3a-1.3.log`). Stack encerrado com
    `make down`; volumes preservados.
  - Histórico: 1.3 entregou o relay com Redpanda real nos testes e no
    stack (logs `/tmp/opencode/mvn-1.3-relay.log`,
    `make-up-3a-1.3.log`, `validate-relay-stack-1.3.log`,
    `make-test-3a-1.3.log`). 1.2 entregou Redpanda/Spring Kafka/tópicos/
    ADR-0011 (`make-up-3a-1.2.log`, `make-test-3a-1.2.log`). 1.1 entregou a
    V7 e os eventos na tx das transições, com cancel-unknown→reconcile
    gravando `payment.canceled` uma única vez
    (`mvn-1.1-focused.log`, `make-test-3a-1.1.log`). Pré-checagem da 1.2:
    nenhuma rota ativa leva a `SETTLED`/`REFUNDED` (só domínio +
    `PaymentStatusTest` direto, sem o recorder).
- Processo ainda em execução ou bloqueio — nenhum. Stack Compose encerrado
  após o e2e.
- Itens levantados na etapa 0 para a etapa 2:
  - **Teste direto de PSP fora de transação (L1):** afirmar que, durante a
    chamada ao gateway, não há transação vinculada à thread
    (`TransactionSynchronizationManager.isActualTransactionActive() == false`)
    no worker.
  - **Regressão L2 (mesma chave após falha):** repetir a criação com a
    mesma `Idempotency-Key` após falha do worker deve seguir vinculada ao
    pagamento original, sem gerar outra autorização efetiva no PSP. Hoje,
    no fluxo síncrono, a falha da tx2 libera a reserva e a repetição cria
    novo pagamento/nova autorização — corrigir na 2.2 e comprovar com esse
    teste.
  - Restam de L2/L3 para as etapas seguintes: variante `DECLINED` com
    falha na tx2 e demais pontos de falha; arestas de reconcile
    (`no_state_change` quando o PSP não capturou; `CAPTURED`/`CANCELED` a
    partir de `PENDING`) — cobrir na 3.3; cancel-unknown no e2e na 2.3.
