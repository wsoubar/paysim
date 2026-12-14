# ADR-0005 — Idempotência da criação de pagamentos

- **Status:** Aceita
- **Data:** 2026-12-14

## Contexto

A criação de pagamento é uma operação não idempotente por natureza: repetir a
requisição não pode gerar duas cobranças. O cliente pode repetir por timeout,
erro de rede ou retry automático. É preciso garantir isso sob concorrência, sem
depender de `synchronized` ou de um único nó.

## Decisão

### Localização

A idempotência pertence ao módulo `payments`. A tabela é
`payment_idempotency_key`, com prefixo do módulo conforme o ADR-0003.

### Chave e corpo

- `Idempotency-Key` é obrigatório no `POST /v1/payments`.
- O header é validado: 1 a 255 caracteres do conjunto `[A-Za-z0-9._:-]`.
  Ausente ou inválido retorna `400` com `missing_idempotency_key` ou
  `invalid_idempotency_key`.
- O hash é SHA-256 de `operação + "\n" + JSON canônico` do DTO **já validado**.
  Mapas têm chaves ordenadas, então a ordem das chaves no JSON recebido não
  altera o hash.
- A restrição única é `(merchant_id, idempotency_key)`. A mesma chave em
  comerciantes diferentes é independente.

### Transação única

Na mesma transação:

1. reserva da chave;
2. criação do pagamento;
3. gravação do histórico de status;
4. armazenamento do status e do corpo da resposta.

Se qualquer etapa falhar, a transação inteira é desfeita, inclusive a reserva.
Assim, um retry com a mesma chave não encontra uma chave “presa”. Há teste que
injeta falha após a reserva e prova que o retry funciona.

### Concorrência

- A reserva usa `INSERT ... ON CONFLICT (merchant_id, idempotency_key) DO
  NOTHING`.
- Quem não inseriu faz `SELECT ... FOR UPDATE` na linha existente, aguardando a
  transação vencedora terminar.
- A constraint do banco é a garantia final: apenas uma transação cria o
  pagamento. Nenhum `synchronized` é usado.

### Replay e conflito

- Mesma chave + mesmo hash: devolve **status e corpo armazenados** e o header
  `Idempotent-Replayed: true`, sem criar outro pagamento.
- Mesma chave + hash diferente: `422` com código `idempotency_conflict`.
  O pagamento original permanece intacto.
- O TTL é configurável (`paysim.idempotency.ttl`, padrão `PT24H`).

### Expiração

- Uma linha expirada pode ser reaproveitada. A transação faz `SELECT ... FOR
  UPDATE`, atualiza hash, `created_at` e `expires_at`, limpa a resposta e cria o
  novo pagamento.
- A condição de corrida do reaproveitamento é coberta pelo lock da linha: só
  uma transação assume a chave; as demais esperam e veem a nova reserva, seja
  para replay (mesmo corpo) ou `422` (corpo diferente).
- Há teste concorrente que expira uma chave e dispara N requisições com o mesmo
  corpo, provando exatamente um pagamento novo.

## Consequências

- A garantia é local ao PostgreSQL e sobrevive a reinícios.
- O corpo de resposta é armazenado como texto JSON para replay fiel.
- Chaves expiradas são reutilizáveis; clientes devem usar chaves únicas por
  tentativa lógica de negócio.
- Limpeza de linhas expiradas não é feita nesta fase; o índice em `expires_at`
  deixa o caminho aberto para uma rotina futura.
- O hash é sensível a diferenças de corpo, inclusive espaços em campos textuais.
  Isso é intencional: corpos diferentes são tratados como operações diferentes.

## Alternativas consideradas

- **Redis com SETNX:** adiciona dependência e uma segunda fonte de verdade;
  fica para a fase de endurecimento/observabilidade se necessário.
- **`synchronized`/lock em memória:** não funciona com múltiplos nós nem
  sobrevive a reinícios.
- **Coluna `idempotency_key` em `payment` com unique:** não armazena a resposta
  original nem distingue conflito de replay com o mesmo status.
- **Chave só no header sem persistir a resposta:** não permite replay fiel nem
  diferenciar corpo igual de diferente.
