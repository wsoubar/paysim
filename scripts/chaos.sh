#!/usr/bin/env bash
# Resilience check for the async authorization path with the real Compose stack.
# Creates fresh data only; never resets the database or the PSP simulator.
set -Eeuo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(dirname "$SCRIPT_DIR")"
cd "$REPO_ROOT"

if [[ -f .env ]]; then
  set -a
  # shellcheck disable=SC1091
  . ./.env
  set +a
fi

API_URL="${API_URL:-http://localhost:${PAYMENTS_API_PORT:-8080}}"
PSP_URL="${PSP_URL:-http://localhost:${PSP_SIMULATOR_PORT:-8081}}"
ADMIN_KEY="${PAYSIM_ADMIN_API_KEY:-dev-admin-key-change-me}"
PAYMENT_COUNT="${CHAOS_PAYMENT_COUNT:-6}"
MAX_WAIT_SECONDS="${CHAOS_MAX_WAIT_SECONDS:-90}"
PAUSE_SECONDS="${CHAOS_PAUSE_SECONDS:-8}"
COMPOSE=(docker compose --profile core)
HEADERS_FILE="$(mktemp)"
BROKER_PAUSED=0
RUN_ID="$(date -u +%Y%m%dT%H%M%SZ)-$$"
MERCHANT_KEY=""
declare -a PAYMENT_IDS=()

fail() {
  echo "FALHOU: $*" >&2
  if [[ -n "${BODY:-}" ]]; then
    echo "Resposta: $BODY" >&2
  fi
  exit 1
}

request() {
  local method="$1" url="$2" body="${3:-}"
  shift 3 || true
  local args=(-sS --max-time 15 -X "$method" "$url" -H 'Content-Type: application/json' "$@")
  if [[ -n "$body" ]]; then
    args+=(-d "$body")
  fi
  local raw
  raw="$(curl "${args[@]}" -D "$HEADERS_FILE" -w '\n%{http_code}')" \
    || fail "curl falhou: $method $url"
  STATUS="${raw##*$'\n'}"
  BODY="${raw%$'\n'*}"
}

expect_status() {
  [[ "$STATUS" == "$1" ]] || fail "$2: HTTP esperado $1, recebido $STATUS"
}

field() {
  jq -r "$1 // empty" <<<"$BODY"
}

header() {
  awk -v name="$1" '
    index(tolower($0), tolower(name) ":") == 1 {
      sub(/^[^:]*:[[:space:]]*/, ""); sub(/\r$/, ""); print
    }
  ' "$HEADERS_FILE"
}

restore_broker() {
  if (( BROKER_PAUSED )); then
    echo "Restaurando Redpanda..." >&2
    "${COMPOSE[@]}" unpause redpanda >/dev/null || true
    BROKER_PAUSED=0
  fi
}

cleanup() {
  local exit_code=$?
  restore_broker
  rm -f "$HEADERS_FILE"
  exit "$exit_code"
}

trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

for cmd in curl jq docker; do
  command -v "$cmd" >/dev/null 2>&1 || fail "comando obrigatório ausente: $cmd"
done
[[ "$PAYMENT_COUNT" =~ ^[1-9][0-9]*$ ]] || fail "CHAOS_PAYMENT_COUNT deve ser inteiro positivo"
[[ "$MAX_WAIT_SECONDS" =~ ^[1-9][0-9]*$ ]] || fail "CHAOS_MAX_WAIT_SECONDS deve ser inteiro positivo"
[[ "$PAUSE_SECONDS" =~ ^[1-9][0-9]*$ ]] || fail "CHAOS_PAUSE_SECONDS deve ser inteiro positivo"

wait_healthy() {
  local url="$1" name="$2" deadline=$((SECONDS + 90))
  until curl -fsS --max-time 2 "$url" >/dev/null 2>&1; do
    (( SECONDS < deadline )) || fail "$name não ficou saudável em 90 segundos"
    sleep 2
  done
}

echo "== Aguarda API e PSP (sem resetar dados existentes)"
wait_healthy "$API_URL/actuator/health" payments-api
wait_healthy "$PSP_URL/health" psp-simulator

echo "== Cria comerciante e $PAYMENT_COUNT pagamentos novos"
request POST "$API_URL/v1/admin/merchants" "{\"name\":\"Chaos $RUN_ID\"}" \
  -H "Authorization: Bearer $ADMIN_KEY"
expect_status 201 "criação de comerciante"
MERCHANT_KEY="$(field '.api_key')"
MERCHANT_ID="$(field '.id')"
[[ -n "$MERCHANT_KEY" && -n "$MERCHANT_ID" ]] || fail "resposta do comerciante sem identificadores"

echo "== Pausa Redpanda antes de criar o lote"
"${COMPOSE[@]}" pause redpanda >/dev/null || fail "não foi possível pausar Redpanda"
BROKER_PAUSED=1

for ((i = 1; i <= PAYMENT_COUNT; i++)); do
  token="tok_chaos_${RUN_ID//[^[:alnum:]]/}_${i}"
  body="{\"amount_cents\":1000,\"currency\":\"BRL\",\"method\":\"CARD\",\"payment_token\":\"$token\",\"description\":\"Chaos resilience batch\",\"metadata\":{\"order_id\":\"$RUN_ID-$i\"}}"
  request POST "$API_URL/v1/payments" "$body" \
    -H "Authorization: Bearer $MERCHANT_KEY" \
    -H "Idempotency-Key: chaos-$RUN_ID-$i"
  expect_status 202 "criação assíncrona $i"
  [[ "$(field '.status')" == "PENDING" ]] || fail "pagamento $i não iniciou PENDING"
  payment_id="$(field '.id')"
  [[ -n "$payment_id" ]] || fail "pagamento $i sem id"
  [[ "$(header Location)" == "/v1/payments/$payment_id" ]] || fail "pagamento $payment_id sem Location correta"
  PAYMENT_IDS+=("$payment_id")
done

echo "== Mantém Redpanda indisponível durante o fluxo"
sleep "$PAUSE_SECONDS"

for payment_id in "${PAYMENT_IDS[@]}"; do
  request GET "$PSP_URL/sim/admin/requests?reference=$payment_id&limit=1000" ""
  expect_status 200 "consulta do simulador durante indisponibilidade"
  [[ "$(jq 'length' <<<"$BODY")" == "0" ]] \
    || fail "PSP recebeu autorização de $payment_id enquanto o broker estava pausado"
done

echo "== Retoma Redpanda e aguarda convergência"
"${COMPOSE[@]}" unpause redpanda >/dev/null || fail "não foi possível retomar Redpanda"
BROKER_PAUSED=0

deadline=$((SECONDS + MAX_WAIT_SECONDS))
while (( SECONDS < deadline )); do
  all_authorized=1
  for payment_id in "${PAYMENT_IDS[@]}"; do
    request GET "$API_URL/v1/payments/$payment_id" "" \
      -H "Authorization: Bearer $MERCHANT_KEY"
    expect_status 200 "consulta do pagamento $payment_id"
    status="$(field '.status')"
    if [[ "$status" != "AUTHORIZED" ]]; then
      if [[ "$status" == "FAILED" || "$status" == "DECLINED" || "$status" == "CANCELED" ]]; then
        fail "pagamento $payment_id terminou em estado inesperado $status"
      fi
      all_authorized=0
    fi
  done
  (( all_authorized )) && break
  sleep 1
done
(( all_authorized )) || fail "lote não convergiu para AUTHORIZED em $MAX_WAIT_SECONDS segundos"

echo "== Confere chamadas e autorizações efetivas no simulador"
for payment_id in "${PAYMENT_IDS[@]}"; do
  request GET "$PSP_URL/sim/admin/requests?reference=$payment_id&limit=1000" ""
  expect_status 200 "consulta final do simulador"
  calls="$(jq 'length' <<<"$BODY")"
  [[ "$calls" -ge 1 ]] || fail "simulador não registrou chamada para $payment_id"
  expected_key="auth-$payment_id"
  jq -e --arg key "$expected_key" 'all(.[]; .operation == "AUTHORIZE" and .idempotency_key == $key)' \
    <<<"$BODY" >/dev/null \
    || fail "chamada de $payment_id tem operação ou chave idempotente inesperada"
  [[ "$(jq '[.[].idempotency_key] | unique | length' <<<"$BODY")" == "1" ]] \
    || fail "chamadas repetidas de $payment_id usaram chaves diferentes"
  [[ "$(jq '[.[].psp_reference | select(. != null)] | unique | length' <<<"$BODY")" == "1" ]] \
    || fail "simulador registrou mais de uma autorização efetiva para $payment_id"
  [[ "$(jq '[.[] | select(.status == 201)] | length' <<<"$BODY")" -ge 1 ]] \
    || fail "nenhuma chamada de autorização efetiva foi registrada para $payment_id"
  expected_psp_reference="$(jq -r '[.[].psp_reference | select(. != null)] | unique | .[0]' <<<"$BODY")"
  request GET "$PSP_URL/psp/v1/authorizations/by-reference/$payment_id" ""
  expect_status 200 "verificação da autorização efetiva no PSP"
  jq -e --arg id "$payment_id" --arg psp_ref "$expected_psp_reference" \
    '.status == "AUTHORIZED" and .reference == $id and .psp_reference == $psp_ref' \
    <<<"$BODY" >/dev/null \
    || fail "autorização PSP efetiva ausente ou divergente para $payment_id"
  echo "$payment_id: calls=$calls, effective_authorizations=1, key=$expected_key"
done

echo "CHAOS OK: $PAYMENT_COUNT/$PAYMENT_COUNT pagamentos AUTHORIZED após pausa/restauração do broker."
