# ADR-0010 — Política de resiliência das chamadas ao PSP

- **Status:** Aceita
- **Data:** 2026-12-14

## Contexto

Chamadas síncronas ao PSP podem falhar de jeitos com significados diferentes:
recusa de negócio (4xx — o PSP certamente não cobrou), falha transitória de
infraestrutura (5xx, timeout — o PSP pode ter cobrado), ou indisponibilidade
comprovada (conexão recusada, connect timeout, circuit breaker aberto antes
de qualquer tentativa — o PSP certamente não recebeu). Confundir essas classes
marca pagamentos como `FAILED` quando podem estar autorizados, ou mantém
`PENDING` um pagamento que nunca foi enviado. Além disso, retry sem chave de
idempotência estável pode duplicar cobranças.

## Decisão

### Timeouts e tentativas

- Connect timeout padrão **1s** e read timeout padrão **2s**
  (`PSP_CONNECT_TIMEOUT`, `PSP_READ_TIMEOUT`), sempre explícitos.
- No máximo **3 tentativas** no total (`PSP_RETRY_MAX_ATTEMPTS`), com backoff
  exponencial de 200ms com teto de 1s e jitter 0.5
  (`PSP_RETRY_INITIAL_BACKOFF`, `PSP_RETRY_MAX_BACKOFF`, `PSP_RETRY_JITTER`).
- Retry envolve o circuit breaker (Retry fora, CB dentro): **cada tentativa**
  é contabilizada pelo CB. O retry repete apenas falhas transitórias de
  transporte (`PspTransportException`) e 5xx (`PspServerException`), sempre
  com a mesma chave de idempotência derivada do pagamento (ADR-0009).
- Nunca são repetidos: recusas de negócio (201 `DECLINED` nem chega a ser
  exceção; 4xx vira `REJECTED`), respostas inválidas
  (`PspProtocolException`) e `CallNotPermittedException`.

### Circuit breaker

- Janela deslizante por contagem de 10 chamadas, mínimo de 5 para avaliar,
  abre a 50% de falhas; estado aberto por 5s; half-open com 2 chamadas
  permitidas (`PSP_CB_*`).
- São contabilizadas como falha apenas exceções de infraestrutura
  (transporte, 5xx, protocolo). Recusas de negócio (4xx) **não** entram na
  taxa de falha: o PSP respondeu e está saudável.
- Com o CB aberto, a chamada falha rápido, sem tocar no PSP.

### Classificação do resultado

| Situação final | Outcome | Efeito no pagamento |
| --- | --- | --- |
| PSP respondeu (aprovado/recusado/capturado/cancelado) | `RESOLVED` | Aplica o estado correspondente |
| 4xx indicando requisição não processada | `REJECTED` | Criação: `FAILED`; captura/cancelamento: HTTP 422 `psp_rejected`, estado mantido |
| Connection refused ou connect timeout em todas as tentativas, ou CB aberto sem nenhuma tentativa indeterminada | `UNAVAILABLE` | Criação: `FAILED` (`psp_unavailable`/`circuit_open`); captura/cancelamento: HTTP 503 `psp_unavailable` |
| Read timeout ou 5xx após esgotar retries, resposta inválida | `UNKNOWN` | Permanece `PENDING` (criação) ou `AUTHORIZED` (captura/cancelamento) com HTTP 202, aguardando conciliação |
| CB abre **depois** de alguma tentativa indeterminada (timeout/5xx/protocolo) | `UNKNOWN` | Idem: uma tentativa anterior pode ter sido processada; bloquear a seguinte não prova o contrário |

Resumo da regra de ouro: `UNAVAILABLE`/`FAILED` só é aceitável quando está
provado que o PSP não processou nada. Qualquer dúvida vira `UNKNOWN` e o
pagamento fica conciliável via
`POST /v1/admin/payments/{id}/reconcile`, que consulta o PSP pela referência
externa e nunca cria uma nova cobrança.

### Latência no pior caso

Com os padrões acima, a chamada lógica mais lenta é:

```text
3 tentativas × (connect 1s + read 2s) + backoff (200ms + 400ms) ≈ 9,6s
```

Na prática (conexão estabelecida de imediato, reads estourando o timeout):

```text
3 × 2s (read timeout) + ~0,6s de backoff ≈ 6,6s
```

Se o circuit breaker estiver aberto, a resposta é imediata (ordem de
dezenas de milissegundos), sem nenhuma chamada de rede.

### Métricas

Cada chamada lógica emite `paysim.psp.calls` (tags `operation`/`outcome`) e
`paysim.psp.call.duration`; CB e retry exportam as métricas padrão do
Resilience4j via Micrometer (ver `PspClientConfiguration`).

## Consequências

- Um pagamento nunca é marcado `FAILED` por um resultado que o PSP talvez
  tenha processado; o preço é manter pagamentos `PENDING` conciliáveis até
  uma consulta ao PSP confirmar o estado real.
- O teto de latência da borda síncrona é previsível (~6,6s típico no pior
  caso, ~9,6s absoluto), o que deve ser considerado por clientes da API.
- Faturamento duplicado por retry é evitado pela chave estável
  (`auth-{paymentId}` etc.); o simulador honra a mesma chave.
- Ajustar a política é só configuração (`PSP_*` no ambiente); nenhum caso de
  uso precisa mudar.

## Alternativas consideradas

- **Retry dentro do CB (CB fora):** uma chamada lógica inteira contaria como
  uma única chamada no CB, escondendo falhas repetidas do provedor e
  atrasando a abertura do circuito.
- **FAILED para todo erro após retries:** simples, mas incorreto —
  transformaria timeouts em que o PSP autorizou em falhas definitivas e a
  conciliação perderia o pagamento.
- **Sem CB, só timeout+retry:** continuaria martelando um PSP fora do ar a
  cada requisição de comerciante, com latência cheia em todas elas.
- **Backoff fixo sem jitter:** retries sincronizados de vários clientes
  podem montar uma onda contra um PSP que acabou de voltar; o jitter é
  barato e já vem do Resilience4j.
