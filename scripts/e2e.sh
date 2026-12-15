#!/usr/bin/env bash
# E2E da Fase 3A: exercita autorização assíncrona, PSP e conciliação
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
  local args=(-sS --max-time 15 -X "$method" "$url" -H "Content-Type: application/json" "$@")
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

expect_unknown_timeout() {
  local error
  error=$(field '.last_psp_error')
  case "$error" in
    psp_timeout|circuit_open) ;;
    *) fail "esperava psp_timeout ou circuit_open após tentativa incerta, veio '$error' ($1)" ;;
  esac
}

header() {
  awk -v name="$1" '
    index(tolower($0), tolower(name) ":") == 1 {
      sub(/^[^:]*:[[:space:]]*/, ""); sub(/\r$/, ""); print
    }
  ' "$HEADERS_FILE"
}

# Em PENDING, last_psp_error distingue um resultado desconhecido da fila.
poll_payment() {
  local id="$1" deadline=$(( SECONDS + 30 ))
  while (( SECONDS < deadline )); do
    request GET "$API_URL/v1/payments/$id" "" "${auth[@]}"
    expect_status 200 "consulta do pagamento $id"
    if [ "$(field '.status')" != "PENDING" ] || [ -n "$(field '.last_psp_error')" ]; then
      return
    fi
    sleep 0.25
  done
  fail "timeout após 30s aguardando o worker para pagamento $id"
}

create_payment_pending() {
  request POST "$API_URL/v1/payments" "$1" \
    "${auth[@]}" -H "Idempotency-Key: $2"
  expect_status 202 "criação assíncrona"
  expect_field "PENDING" '.status' "criação inicia PENDING"
  expect_field "$MERCHANT_ID" '.merchant_id' "pagamento do comerciante"
  PAYMENT_ID=$(field '.id')
  [ -n "$PAYMENT_ID" ] || fail "criação sem id"
  [ "$(header Location)" = "/v1/payments/$PAYMENT_ID" ] \
    || fail "criação sem Location para pagamento $PAYMENT_ID"
}

reconcile_payment() {
  local id="$1" deadline=$(( SECONDS + 20 ))
  while (( SECONDS < deadline )); do
    request POST "$API_URL/v1/admin/payments/$id/reconcile" "{}" \
      -H "Authorization: Bearer $ADMIN_KEY"
    expect_status 200 "conciliação do pagamento $id"
    case "$(field '.reason')" in
      circuit_open) sleep 1 ;;
      *) return ;;
    esac
  done
  fail "circuit breaker continuou aberto durante a conciliação de $id"
}

step() { echo; echo "== $1"; }

wait_healthy() {
  local url="$1" name="$2" tries=60
  until curl -fsS --max-time 2 "$url" >/dev/null 2>&1; do
    tries=$((tries - 1))
    [ "$tries" -gt 0 ] || { echo "ERRO: $name não ficou saudável em $url" >&2; exit 1; }
    sleep 2
  done
}

payment_body() {
  # $1 amount_cents $2 token
  printf '{"amount_cents":%s,"currency":"BRL","method":"CARD","payment_token":"%s","description":"E2E","metadata":{"order_id":"e2e-1"}}' "$1" "$2"
}

# Restaura o simulador mesmo se uma asserção falhar.
reset_simulator_faults() {
  curl -sS --max-time 5 -X POST "$PSP_URL/sim/admin/failure-rate" \
    -H 'Content-Type: application/json' -d '{"error_rate":0.0}' >/dev/null 2>&1 || true
  curl -sS --max-time 5 -X POST "$PSP_URL/sim/admin/latency" \
    -H 'Content-Type: application/json' -d '{"latency_ms":0}' >/dev/null 2>&1 || true
}
trap 'reset_simulator_faults; rm -f "$HEADERS_FILE"' EXIT

step "Preparação: aguarda serviços e limpa o estado do simulador"
wait_healthy "$API_URL/actuator/health" "payments-api"
wait_healthy "$PSP_URL/health" "psp-simulator"
reset_simulator_faults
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

step "1. Aprovado: 202 PENDING, depois AUTHORIZED"
create_payment_pending "$(payment_body 1000 tok_approved)" e2e-approved-1
APPROVED_ID="$PAYMENT_ID"
APPROVED_BODY="$BODY"
APPROVED_LOCATION=$(header Location)
poll_payment "$APPROVED_ID"
expect_field "AUTHORIZED" '.status' "pagamento aprovado"
[ -n "$(field '.psp_reference')" ] || fail "pagamento aprovado sem psp_reference"

step "2. Replay devolve a resposta original, mesmo após autorização"
create_payment_pending "$(payment_body 1000 tok_approved)" e2e-approved-1
[ "$BODY" = "$APPROVED_BODY" ] || fail "replay mudou o corpo original"
[ "$(header Location)" = "$APPROVED_LOCATION" ] || fail "replay mudou o Location original"
[ "$(header Idempotent-Replayed)" = "true" ] || fail "replay sem Idempotent-Replayed: true"

step "3. Captura do pagamento aprovado"
request POST "$API_URL/v1/payments/$APPROVED_ID/capture" "{}"   "${auth[@]}" -H 'Idempotency-Key: e2e-capture-1'
expect_status 200 "captura"
expect_field "CAPTURED" '.status' "pagamento capturado"

step "4. Recusa após a criação assíncrona"
create_payment_pending "$(payment_body 1005 tok_declined_0002)" e2e-declined-1
poll_payment "$PAYMENT_ID"
expect_field "DECLINED" '.status' "pagamento recusado"
expect_field "insufficient_funds" '.decline_code' "código de recusa"

step "5. Aprovado e cancelado"
create_payment_pending "$(payment_body 2000 tok_approved)" e2e-cancel-create-1
CANCEL_ID="$PAYMENT_ID"
poll_payment "$CANCEL_ID"
expect_field "AUTHORIZED" '.status' "pagamento para cancelar"
request POST "$API_URL/v1/payments/$CANCEL_ID/cancel" '{"reason":"cliente desistiu"}'   "${auth[@]}" -H 'Idempotency-Key: e2e-cancel-1'
expect_status 200 "cancelamento"
expect_field "CANCELED" '.status' "pagamento cancelado"

step "6. PSP intermitente: retry até AUTHORIZED"
create_payment_pending "$(payment_body 1052 tok_e2e_intermittent)" e2e-intermittent-1
poll_payment "$PAYMENT_ID"
expect_field "AUTHORIZED" '.status' "retry após erros HTTP 500"

step "7. Resultado desconhecido de cancelamento: conciliação confirma CANCELED"
create_payment_pending "$(payment_body 2000 tok_approved)" e2e-cancel-unknown-create
CANCEL_UNKNOWN_ID="$PAYMENT_ID"
poll_payment "$CANCEL_UNKNOWN_ID"
expect_field "AUTHORIZED" '.status' "pagamento para cancelamento com timeout"
request POST "$PSP_URL/sim/admin/latency" '{"latency_ms":3000}'
expect_status 200 "latência acima do read timeout padrão (2s)"
request POST "$API_URL/v1/payments/$CANCEL_UNKNOWN_ID/cancel" '{}'   "${auth[@]}" -H 'Idempotency-Key: e2e-cancel-unknown'
expect_status 202 "cancelamento com resultado desconhecido"
expect_field "AUTHORIZED" '.status' "estado local antes da conciliação"
expect_unknown_timeout "cancelamento"
request POST "$PSP_URL/sim/admin/latency" '{"latency_ms":0}'
expect_status 200 "restaura latência"
reconcile_payment "$CANCEL_UNKNOWN_ID"
expect_field "true" '.reconciled' "conciliação do cancelamento"
expect_field "CANCELED" '.payment.status' "cancelamento registrado pelo PSP"

step "8. Timeout: autorização PENDING, conciliação confirma AUTHORIZED"
create_payment_pending "$(payment_body 1051 tok_timeout)" e2e-timeout-1
TIMEOUT_ID="$PAYMENT_ID"
poll_payment "$TIMEOUT_ID"
expect_field "PENDING" '.status' "resultado desconhecido"
expect_unknown_timeout "autorização"
reconcile_payment "$TIMEOUT_ID"
expect_field "true" '.reconciled' "conciliação do timeout"
expect_field "AUTHORIZED" '.payment.status' "autorização registrada pelo PSP"

step "9. Timeout perdido: conciliação não encontra registro"
create_payment_pending "$(payment_body 1000 tok_timeout_lost)" e2e-timeout-lost-1
LOST_ID="$PAYMENT_ID"
poll_payment "$LOST_ID"
expect_field "PENDING" '.status' "resultado desconhecido sem registro"
expect_unknown_timeout "autorização sem registro"
reconcile_payment "$LOST_ID"
expect_field "false" '.reconciled' "PSP sem registro"
expect_field "psp_not_found" '.reason' "consulta efetivamente alcançou o PSP"
expect_field "PENDING" '.payment.status' "pagamento permanece PENDING"

step "10. PSP fora: circuit breaker interrompe chamadas ao PSP"
request POST "$PSP_URL/sim/admin/failure-rate" '{"error_rate":1.0}'
expect_status 200 "liga failure-rate"
CB_FAILED_ID=""
for i in 1 2 3 4; do
  create_payment_pending "$(payment_body 3000 tok_approved)" "e2e-cb-$i"
  poll_payment "$PAYMENT_ID"
  if [ "$(field '.status')" = "FAILED" ] && [ "$(field '.last_psp_error')" = "circuit_open" ]; then
    CB_FAILED_ID="$PAYMENT_ID"
    break
  fi
done
[ -n "$CB_FAILED_ID" ] || fail "circuit breaker não bloqueou uma autorização"
request GET "$PSP_URL/sim/admin/requests?reference=$CB_FAILED_ID" ""
expect_status 200 "registro do simulador para o pagamento bloqueado"
expect_field "0" 'length' "nenhuma requisição ao PSP com o circuito aberto"

step "E2E OK: todos os 10 cenários da Fase 3A passaram"
