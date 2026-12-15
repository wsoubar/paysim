# Fase 3A — Eventos e autorização assíncrona

A Fase 2 está concluída. Este plano detalha a primeira parte da Fase 3 de
[PHASES.md](../PHASES.md). Webhooks de entrada e saída ficam para a Fase 3B.
Ledger e estornos ficam para a Fase 4.

O agente `pag_luna` (GPT-6 Luna) e outros agentes Luna executam frentes
independentes e pequenas, sob revisão do Codex. O plano e o
[registro de retomada](FASE-3A-ANDAMENTO.md) ficam no checkout para que
outra sessão possa continuar com o mesmo contexto.

## Como executar e retomar

1. Leia o [AGENTS.md](../../AGENTS.md), este plano e o registro de retomada.
   Confira `git status --short --branch`, `git log -5 --oneline` e o diff
   local antes de editar. Preserve o trabalho existente. Se houver divergência
   com o registro, confira os arquivos e commits antes de atualizar o registro.
2. Trabalhe em **uma subtarefa por sessão**. Antes de editar, registre qual
   começou, os arquivos esperados e a próxima validação. Para cada subtarefa
   extraída do plano, defina um resultado verificável. Pare antes de iniciar
   a próxima.
3. Se um comando demorar, consulte o processo e a última saída antes de
   decidir se deve aguardar, interromper ou relatar o bloqueio. Evite iniciar
   uma segunda cópia de um comando em execução. Em falha transitória, faça
   no máximo duas tentativas no total. Em falha reproduzível, investigue a
   causa. Registre o comando e a saída que explica o resultado.
4. Após cada avanço verificável, atualize o registro com arquivos, evidência,
   pendências e próximo passo. Se a sessão cair antes da atualização, use o
   diff e o histórico para localizar o trabalho parcial e revalide o que
   estiver incerto. Preserve alterações de código e testes já feitas.
5. Use testes focados durante a implementação e rode `make test` ao fechar
   cada etapa. Rode `make e2e` quando mudar o fluxo integrado e nos marcos
   listados abaixo. Registre explicitamente validações pendentes ou
   bloqueadas. Ao fechar uma etapa, mostre a saída real dos testes e o diff
   resumido. Faça um commit por subtarefa validada. No fechamento da 3A,
   faça push dos commits. As tags `fase-N` marcam fases completas, e
   `fase-3` fica para quando a 3B também estiver concluída.

## 0. Conferir a base

- **0.1** Execute `make test` e registre o resultado dos dois módulos.
- **0.2** Execute `make e2e` e registre o resultado dos cenários.
- **0.3** Identifique código e testes que comprovem que o PSP é chamado fora
  de transação de banco, que o reconcile recupera falha após autorização
  no PSP sem autorizar de novo e que recupera captura e cancelamento com
  resultado desconhecido. Liste o que faltar e proponha como cobrir.

Feche a etapa 0 com um plano curto para as etapas 1 a 4. Aguarde aprovação
antes da primeira mudança de implementação.

## 1. Outbox e broker

- **1.1** Adicione o outbox por migração Flyway, com envelope versionado e
  campos de publicação. Grave os eventos de resultado na mesma transação
  das transições efetivas, incluindo as de captura, cancelamento e
  conciliação. Comprove com testes de commit e rollback.
- **1.2** Adicione Redpanda single-node ao Compose e configure Spring Kafka.
  Defina os tópicos `payments.authorization-requests` e `payments.events`,
  com `payment_id` como chave. Registre a escolha no ADR-0011. Caso haja
  incompatibilidade com a stack, apresente a evidência antes de trocar o broker.
- **1.3** Implemente o relay em lotes com `FOR UPDATE SKIP LOCKED` e
  confirmação do broker antes de definir `published_at`. Configure
  `acks=all` e produtor idempotente. Valide publicação, recuperação com
  broker indisponível e entrega pelo menos uma vez. A janela entre o ACK do
  broker e o commit do relay pode gerar duplicatas. Verifique a ordem por
  pagamento com relays concorrentes e retentativas. A chave da partição
  preserva a ordem de chegada ao broker.
- **1.4** Documente em `docs/EVENTS.md` o envelope, as chaves, os tópicos e
  os eventos `payment.authorization_requested`, `payment.authorized`,
  `payment.declined`, `payment.failed`, `payment.captured` e
  `payment.canceled`. Mantenha o contrato HTTP síncrono da Fase 2 até a etapa 2.

## 2. Autorização assíncrona

- **2.1** Prepare o worker no mesmo deployable, reutilizando `PspGateway` e
  a chave `auth-{paymentId}`. O worker verifica se o pagamento segue
  `PENDING`, chama o PSP fora de transação e aplica o resultado e o evento
  na mesma transação.
- **2.2** Ligue a criação assíncrona junto com o worker funcional. O
  `POST /v1/payments` passa a retornar `202 Accepted` com `Location` e
  pagamento `PENDING`. Persista chave de idempotência, pagamento, histórico
  e `payment.authorization_requested` na mesma transação. Preserve o replay
  da resposta original e verifique o comportamento de chaves existentes.
- **2.3** Atualize o contrato HTTP, o OpenAPI e o `make e2e` para consultar
  o resultado com prazo máximo definido. Cubra autorização recusada,
  resultado desconhecido e replay. Captura e cancelamento seguem síncronos.

## 3. Duplicatas, falhas e conciliação

- **3.1** Trate eventos duplicados por `(consumer, event_id)`, com restrição única e
  gravação na mesma transação do efeito local. Confirme o offset após o
  commit. A chave estável do PSP protege o efeito externo em caso de
  redelivery após a chamada e antes do commit. Teste as duas janelas.
- **3.2** Adicione retentativas com backoff e DLT para o consumidor ativo.
  Teste que uma mensagem inválida chega à DLT e a partição segue
  processando. Após esgotar retries com resultado desconhecido, o pagamento
  fica `PENDING` e segue elegível à conciliação.
- **3.3** Adicione varredura com idade mínima configurável, reutilizando a
  conciliação administrativa. Mantenha o endpoint manual. Teste retomada
  após falha entre a criação e a confirmação e concorrência entre worker,
  varredura e operação manual. A varredura consulta o PSP pela referência
  existente.

## 4. Recuperação integrada e revisão

- **4.1** Implemente `make chaos` para indisponibilizar e restaurar o
  broker durante o fluxo. Use ambiente de teste, prazos definidos e
  restauração do broker mesmo se uma asserção falhar. Confirme a
  convergência de todos os pagamentos do lote e uma única autorização
  efetiva por pagamento. Confira o registro do simulador e diferencie
  chamadas repetidas com a mesma chave de autorizações distintas.
- **4.2** Rode `make test`, `make e2e` e `make chaos`. Revise README,
  arquitetura, domínio, contrato HTTP, exemplos e ADR-0011. Registre a
  conclusão da 3A em `docs/PHASES.md` com a Fase 3B ainda pendente.
  Entregue ao Codex os critérios de aceite com caminhos dos arquivos, testes
  e evidências para revisão.

## Prompt inicial usado no OpenCode

> Leia `AGENTS.md`, `docs/fases/FASE-3A.md` e
> `docs/fases/FASE-3A-ANDAMENTO.md`. Estou usando `openrouter/free`.
> Execute só a subtarefa 0.1. Registre a evidência e o próximo passo no
> arquivo de andamento. Pare após a subtarefa.

## Prompt de retomada

> Leia `AGENTS.md` e os dois arquivos `docs/fases/FASE-3A*.md`. Confira o
> Git e retome só a subtarefa em andamento ou a próxima autorizada. Preserve
> o trabalho parcial, registre evidências e pendências no andamento e pare
> após essa subtarefa.
