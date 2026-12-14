#!/usr/bin/env bash
# E2E da Fase 2: exercita os cenários mágicos do PSP através da payments-api
# com o stack real do Compose (make up) e valida o resultado esperado de cada
# um. Requer: curl, jq e os serviços no ar (health checks verdes).
#
# Uso: make e2e   (sobe o stack, roda este script)
set -u
set -o pipefail

API_URL="${API_URL:-http://localhost:8080}"
PSP_URL="${PSP_URL:-http://localhost:8081}"

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(dirname "$SCRIPT_DIR")"
if [ -f "$REPO_ROOT/.env" ]; then
  set -a
  # shellcheck disable=SC1091
  . "$REPO_ROOT/.env"
  set +a
fi
ADMIN_KEY="${PAYSIM_ADMIN_API_KEY:-dev-admin-key-change-me}"

for cmd in curl jq; do
  command -v "$cmd" >/dev/null 2>&1 || { echo "ERRO: '$cmd' é necessário para o e2e." >&2; exit 1; }
done

HEADERS_FILE="$(mktemp)"
trap 'rm -f "$HEADERS_FILE"' EXIT

fail() {
  echo "FALHOU: $1" >&2
  echo "--- corpo da resposta ---" >&2
  printf '%s\n' "${BODY:-}" >&2
  exit 1
}

# request METHOD URL BODY [curl args...] ; preenche STATUS, BODY e HEADERS_FILE
request() {
  local method="$1" url="$2" body="${3:-}"
  shift 3 || true
  local args=(-sS -X "$method" "$url" -H "Content-Type: application/json" "$@")
  if [ -n "$body" ]; then
    args+=(-d "$body")
  fi
  local raw
  raw=$(curl "${args[@]}" -w '\n%{http_code}' -D "$HEADERS_FILE") \
    || fail "curl falhou em $method $url"
  STATUS="${raw##*$'\n'}"
  BODY="${raw%$'\n'*}"
}

expect_status() {
  [ "$STATUS" = "$1" ] || fail "esperava HTTP $1, veio $STATUS ($2)"
}

# field .jq.expression  -> valor (sem aspas) ou vazio
# (não usar '// empty': jq trata false como vazio nesse operador)
field() {
  printf '%s' "$BODY" | jq -r "if ($1) == null then empty else ($1) end" 2>/dev/null || true
}

expect_field() {
  local actual
  actual=$(field "$2")
  [ "$actual" = "$1" ] || fail "esperava $2 = '$1', veio '$actual' ($3)"
}

step() { echo; echo "== $1"; }

wait_healthy() {
  local url="$1" name="$2" tries=60
  until curl -fsS "$url" >/dev/null 2>&1; do
    tries=$((tries - 1))
    [ "$tries" -gt 0 ] || { echo "ERRO: $name não ficou saudável em $url" >&2; exit 1; }
    sleep 2
  done
}

payment_body() {
  # $1 amount_cents $2 token
  printf '{"amount_cents":%s,"currency":"BRL","method":"CARD","payment_token":"%s","description":"E2E","metadata":{"order_id":"e2e-1"}}' "$1" "$2"
}

# Garante que a taxa de falha do simulador volta a zero mesmo se algo falhar.
reset_failure_rate() {
  curl -sS -X POST "$PSP_URL/sim/admin/failure-rate" \
    -H 'Content-Type: application/json' -d '{"error_rate":0.0}' >/dev/null 2>&1 || true
}
trap 'reset_failure_rate; rm -f "$HEADERS_FILE"' EXIT

step "Preparação: aguarda serviços e limpa o estado do simulador"
wait_healthy "$API_URL/actuator/health" "payments-api"
wait_healthy "$PSP_URL/health" "psp-simulator"
request POST "$PSP_URL/sim/admin/reset" ""
expect_status 204 "reset do simulador"

step "Cria comerciante"
request POST "$API_URL/v1/admin/merchants" '{"name":"Loja E2E"}' \
  -H "Authorization: Bearer $ADMIN_KEY"
expect_status 201 "criar comerciante"
MERCHANT_KEY=$(field '.api_key')
MERCHANT_ID=$(field '.id')
[ -n "$MERCHANT_KEY" ] || fail "comerciante sem api_key"
[ -n "$MERCHANT_ID" ] || fail "comerciante sem id"
auth=(-H "Authorization: Bearer $MERCHANT_KEY")

step "1. Aprovado (amount %100 == 00) -> 201 AUTHORIZED"
request POST "$API_URL/v1/payments" "$(payment_body 1000 tok_approved)" \
  "${auth[@]}" -H 'Idempotency-Key: e2e-approved-1'
expect_status 201 "criação aprovada"
expect_field "AUTHORIZED" '.status' "pagamento aprovado"
expect_field "$MERCHANT_ID" '.merchant_id' "merchant_id presente"
APPROVED_ID=$(field '.id')
[ -n "$(field '.psp_reference')" ] || fail "pagamento aprovado sem psp_reference"
echo "   pagamento=$APPROVED_ID psp_reference=$(field '.psp_reference')"

step "2. Replay idempotente da criação (mesma chave e corpo)"
request POST "$API_URL/v1/payments" "$(payment_body 1000 tok_approved)" \
  "${auth[@]}" -H 'Idempotency-Key: e2e-approved-1'
expect_status 201 "replay da criação"
expect_field "$APPROVED_ID" '.id' "replay devolve o mesmo pagamento"
grep -qi '^Idempotent-Replayed: true' "$HEADERS_FILE" \
  || fail "replay sem header Idempotent-Replayed: true"

step "3. Captura do pagamento aprovado -> 200 CAPTURED"
request POST "$API_URL/v1/payments/$APPROVED_ID/capture" "{}" \
  "${auth[@]}" -H 'Idempotency-Key: e2e-capture-1'
expect_status 200 "captura"
expect_field "CAPTURED" '.status' "pagamento capturado"

step "4. Recusado (tok_declined_0002) -> 201 DECLINED"
request POST "$API_URL/v1/payments" "$(payment_body 1005 tok_declined_0002)" \
  "${auth[@]}" -H 'Idempotency-Key: e2e-declined-1'
expect_status 201 "criação recusada responde 201"
expect_field "DECLINED" '.status' "pagamento recusado"
expect_field "insufficient_funds" '.decline_code' "código de recusa"

step "5. Aprovado + cancelamento -> 200 CANCELED"
request POST "$API_URL/v1/payments" "$(payment_body 2000 tok_approved)" \
  "${auth[@]}" -H 'Idempotency-Key: e2e-cancel-create-1'
expect_status 201 "criação para cancelar"
expect_field "AUTHORIZED" '.status' "pagamento para cancelar"
CANCEL_ID=$(field '.id')
request POST "$API_URL/v1/payments/$CANCEL_ID/cancel" '{"reason":"cliente desistiu"}' \
  "${auth[@]}" -H 'Idempotency-Key: e2e-cancel-1'
expect_status 200 "cancelamento"
expect_field "CANCELED" '.status' "pagamento cancelado"

step "6. Intermitente (amount %100 == 52) -> retry até AUTHORIZED"
request POST "$API_URL/v1/payments" "$(payment_body 1052 tok_e2e_intermittent)" \
  "${auth[@]}" -H 'Idempotency-Key: e2e-intermittent-1'
expect_status 201 "criação intermitente"
expect_field "AUTHORIZED" '.status' "retry após 500s do PSP aprova"

step "7. Timeout (tok_timeout) -> 201 PENDING; reconcile -> AUTHORIZED"
request POST "$API_URL/v1/payments" "$(payment_body 1051 tok_timeout)" \
  "${auth[@]}" -H 'Idempotency-Key: e2e-timeout-1'
expect_status 201 "criação com timeout responde 201"
expect_field "PENDING" '.status' "resultado desconhecido mantém PENDING"
# psp_timeout é o caso comum; circuit_open ocorre se o CB abrir no meio dos
# retries por timeouts anteriores (o resultado continua desconhecido).
case "$(field '.last_psp_error')" in
  psp_timeout|circuit_open) ;;
  *) fail "esperava last_psp_error psp_timeout/circuit_open, veio '$(field '.last_psp_error')'" ;;
esac
TIMEOUT_ID=$(field '.id')

# Os timeouts repetidos contam como falha no circuit breaker: ele pode abrir
# (50% na janela) e o reconcile imediato recebe circuit_open. A conciliação é
# uma operação que se repete depois; aqui aguardamos a duração do estado
# aberto (PT5S por padrão) para a consulta entrar em half-open.
echo "   aguardando o circuit breaker sair do estado aberto..."
sleep 6

request POST "$API_URL/v1/admin/payments/$TIMEOUT_ID/reconcile" "{}" \
  -H "Authorization: Bearer $ADMIN_KEY"
expect_status 200 "reconcile do timeout"
expect_field "true" '.reconciled' "reconcile aplicou o estado do PSP"
expect_field "AUTHORIZED" '.payment.status' "pagamento conciliado"

step "8. Timeout perdido (tok_timeout_lost) -> PENDING; reconcile não encontra"
request POST "$API_URL/v1/payments" "$(payment_body 1000 tok_timeout_lost)" \
  "${auth[@]}" -H 'Idempotency-Key: e2e-timeout-lost-1'
expect_status 201 "criação com timeout perdido"
expect_field "PENDING" '.status' "pagamento perdido fica PENDING"
LOST_ID=$(field '.id')

request POST "$API_URL/v1/admin/payments/$LOST_ID/reconcile" "{}" \
  -H "Authorization: Bearer $ADMIN_KEY"
expect_status 200 "reconcile do timeout perdido"
expect_field "false" '.reconciled' "PSP não tem registro: reconciled=false"
expect_field "PENDING" '.payment.status' "pagamento continua PENDING"

step "9. PSP fora (failure-rate 1.0) -> circuit breaker abre e falha rápido"
request POST "$PSP_URL/sim/admin/failure-rate" '{"error_rate":1.0}'
expect_status 200 "liga failure-rate"

CB_FAILED=""
for i in 1 2 3 4; do
  request POST "$API_URL/v1/payments" "$(payment_body 3000 tok_approved)" \
    "${auth[@]}" -H "Idempotency-Key: e2e-cb-$i"
  expect_status 201 "tentativa $i com PSP em falha responde 201"
  if [ "$(field '.status')" = "FAILED" ]; then
    case "$(field '.last_psp_error')" in
      psp_unavailable|circuit_open) CB_FAILED="$i"; break ;;
    esac
  fi
done
[ -n "$CB_FAILED" ] \
  || fail "circuit breaker não abriu após tentativas com PSP em falha"

START_MS=$(python3 -c 'import time; print(int(time.time()*1000))')
request POST "$API_URL/v1/payments" "$(payment_body 3000 tok_approved)" \
  "${auth[@]}" -H 'Idempotency-Key: e2e-cb-fast'
END_MS=$(python3 -c 'import time; print(int(time.time()*1000))')
expect_status 201 "com CB aberto a API responde 201 com FAILED"
expect_field "FAILED" '.status' "CB aberto conclui FAILED"
case "$(field '.last_psp_error')" in
  psp_unavailable|circuit_open) ;;
  *) fail "esperava last_psp_error psp_unavailable/circuit_open, veio '$(field '.last_psp_error')'" ;;
esac
ELAPSED_MS=$((END_MS - START_MS))
echo "   circuit breaker abriu na tentativa $CB_FAILED; resposta com CB aberto levou ${ELAPSED_MS}ms"
[ "$ELAPSED_MS" -lt 2000 ] \
  || fail "com CB aberto a resposta deveria ser rápida (<2000ms), levou ${ELAPSED_MS}ms"

reset_failure_rate

step "E2E OK: todos os cenários da Fase 2 passaram"
