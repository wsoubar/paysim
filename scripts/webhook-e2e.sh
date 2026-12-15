#!/usr/bin/env bash
# E2E isolado da Fase 3B. Sobe um projeto Compose e volume próprios.
# Não lê .env nem altera o stack padrão. Requer docker compose, curl, jq, openssl, python3.
set -Eeuo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PROJECT="pag-webhook-e2e-${USER:-local}-$$"
TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/pag-webhook-e2e.XXXXXX")"
API_PORT="${WEBHOOK_E2E_API_PORT:-18080}"
PSP_PORT="${WEBHOOK_E2E_PSP_PORT:-18081}"
DB_PORT="${WEBHOOK_E2E_DB_PORT:-15432}"
KAFKA_PORT="${WEBHOOK_E2E_KAFKA_PORT:-19092}"
API="http://127.0.0.1:$API_PORT"
PSP="http://127.0.0.1:$PSP_PORT"
ADMIN="$(openssl rand -hex 32)"
PSP_SECRET="$(openssl rand -hex 32)"
ENC_KEY="$(openssl rand -base64 32 | tr -d '\n')"
RECEIVER_PORT="${WEBHOOK_E2E_RECEIVER_PORT:-$((20000 + $$ % 20000))}"
RECEIVER="http://127.0.0.1:$RECEIVER_PORT/hook"

for cmd in docker curl jq openssl python3; do command -v "$cmd" >/dev/null || { echo "ERRO: $cmd é necessário" >&2; exit 1; }; done
DC=(docker compose -p "$PROJECT" -f "$ROOT/docker-compose.yml" -f "$TMP_DIR/compose.override.yml" --profile core)
export POSTGRES_DB=pag_e2e POSTGRES_USER=pag_e2e POSTGRES_PASSWORD="$(openssl rand -hex 24)"
export POSTGRES_PORT="$DB_PORT" REDPANDA_KAFKA_PORT="$KAFKA_PORT" PAYMENTS_API_PORT="$API_PORT" PSP_SIMULATOR_PORT="$PSP_PORT"
export PAYSIM_ADMIN_API_KEY="$ADMIN" PSP_WEBHOOK_SECRET="$PSP_SECRET" WEBHOOK_ENCRYPTION_KEY="$ENC_KEY"
export SPRING_PROFILES_ACTIVE=dev PAYSIM_WEBHOOKS_DEV_ALLOWED_HOST=host.docker.internal
cat >"$TMP_DIR/compose.override.yml" <<EOF
services:
  payments-api:
    extra_hosts:
      - "host.docker.internal:host-gateway"
EOF

fail() { echo "FALHOU: $*" >&2; exit 1; }
req() { curl -sS --max-time 10 -w '\n%{http_code}' -D "$TMP_DIR/headers" "$@"; }
status() { local raw="$1" expected="$2" actual="${1##*$'\n'}"; [ "$actual" = "$expected" ] || fail "HTTP $expected esperado, veio $actual: ${raw%$'\n'*}"; printf '%s' "${raw%$'\n'*}"; }
wait_url() { local url="$1"; for _ in $(seq 1 120); do curl -fsS --max-time 2 "$url" >/dev/null 2>&1 && return; sleep 2; done; fail "serviço indisponível: $url"; }

# Receiver local: armazena apenas eventos fictícios; primeira tentativa falha, depois responde 204.
cat >"$TMP_DIR/receiver.py" <<'PY'
from http.server import BaseHTTPRequestHandler, HTTPServer
import json, os
path=os.environ['CAPTURE_FILE']; state={'n':0}
class H(BaseHTTPRequestHandler):
 def do_POST(self):
  body=self.rfile.read(int(self.headers.get('Content-Length','0')))
  with open(path,'a') as f: f.write(json.dumps({'body':body.decode(),'headers':dict(self.headers)})+'\n')
  state['n']+=1
  self.send_response(503 if state['n']==1 else 204); self.end_headers()
 def log_message(self,*a): pass
HTTPServer(('0.0.0.0',int(os.environ['PORT'])),H).serve_forever()
PY
CAPTURE_FILE="$TMP_DIR/events.jsonl" PORT="$RECEIVER_PORT" python3 "$TMP_DIR/receiver.py" >/dev/null 2>&1 & RECEIVER_PID=$!

cleanup() {
  # Para somente os serviços criados pelo projeto isolado; mantém volume e diretório para inspeção.
  "${DC[@]}" stop >/dev/null 2>&1 || true
  kill "$RECEIVER_PID" >/dev/null 2>&1 || true
  echo "Stack isolado parado. Volume e evidências mantidos; projeto=$PROJECT evidências=$TMP_DIR"
}
trap cleanup EXIT

echo '== Sobe stack Compose isolado'
"${DC[@]}" up -d --build --wait
wait_url "$API/actuator/health"; wait_url "$PSP/health"

echo '== Cria comerciante e endpoint com receiver que falha uma vez'
merchant=$(status "$(req -X POST "$API/v1/admin/merchants" -H 'Content-Type: application/json' -H "Authorization: Bearer $ADMIN" -d '{"name":"Webhook E2E"}')" 201)
MKEY=$(jq -r .api_key <<<"$merchant"); [ -n "$MKEY" ] && [ "$MKEY" != null ] || fail 'API key ausente'
auth=(-H "Authorization: Bearer $MKEY")
RECEIVER="http://host.docker.internal:$RECEIVER_PORT/hook"
created=$(status "$(req -X POST "$API/v1/webhook-endpoints" "${auth[@]}" -H 'Content-Type: application/json' -d "$(jq -nc --arg url "$RECEIVER" '{url:$url,events:["payment.authorized"]}')")" 201)
WHSECRET=$(jq -r .secret <<<"$created"); [ -n "$WHSECRET" ] && [ "$WHSECRET" != null ] || fail 'segredo de webhook ausente'

echo '== PSP entrega webhook atrasado e duplicado; estado local permanece autorizado'
for token in tok_delayed_webhook tok_duplicate_webhook; do
  payment=$(status "$(req -X POST "$API/v1/payments" "${auth[@]}" -H 'Content-Type: application/json' -H "Idempotency-Key: webhook-e2e-$token" -d "{\"amount_cents\":1000,\"currency\":\"BRL\",\"method\":\"CARD\",\"payment_token\":\"$token\",\"description\":\"E2E webhook\",\"metadata\":{}}")" 202)
  ID=$(jq -r .id <<<"$payment"); [ -n "$ID" ] || fail 'id do pagamento ausente'
  deadline=$((SECONDS+45)); while ((SECONDS<deadline)); do p=$(curl -fsS "$API/v1/payments/$ID" "${auth[@]}"); [ "$(jq -r .status <<<"$p")" = AUTHORIZED ] && break; sleep .5; done
  [ "$(jq -r .status <<<"$p")" = AUTHORIZED ] || fail "PSP não autorizou pagamento $token"
  sleep 4
  [ "$(jq -r .status <<<"$(curl -fsS "$API/v1/payments/$ID" "${auth[@]}")")" = AUTHORIZED ] || fail "webhook atrasado regrediu o estado $token"
  curl -fsS "$PSP/sim/admin/requests?reference=$ID" >"$TMP_DIR/psp-$token.json"
done
deadline=$((SECONDS+45)); while ((SECONDS<deadline)); do n=$(wc -l <"$TMP_DIR/events.jsonl" 2>/dev/null || echo 0); [ "$n" -ge 2 ] && break; sleep 1; done
[ "${n:-0}" -ge 2 ] || fail 'receiver não recebeu retry após 503'
python3 - "$TMP_DIR/events.jsonl" "$WHSECRET" <<'PY'
import sys,json,hmac,hashlib,time
rows=[json.loads(x) for x in open(sys.argv[1])]
assert len(rows)>=2, 'retry merchant após falha não observado'
for row in rows:
 body=row['body'].encode(); headers={k.lower():v for k,v in row['headers'].items()}
 assert 'payment.authorized' in row['body']
 # Saída merchant deve autenticar o corpo com HMAC-SHA256; cabeçalho é contrato X-Webhook-Signature.
 sig=headers.get('x-webhook-signature','')
 assert sig.startswith('v1=') and hmac.compare_digest(sig[3:],hmac.new(sys.argv[2].encode(),body,hashlib.sha256).hexdigest()), 'HMAC merchant inválido'
print('HMAC merchant válido; entrega repetida após falha HTTP 503')
PY

echo '== Confirma chamadas PSP; inbox será verificada no banco isolado'
"${DC[@]}" exec -T postgres psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Atc 'select count(*) from payment_psp_webhook_inbox' >"$TMP_DIR/inbox-count"
COUNT=$(cat "$TMP_DIR/inbox-count"); [ "$COUNT" -ge 2 ] || fail "inbox não contém eventos PSP esperados: $COUNT"
for token in tok_delayed_webhook tok_duplicate_webhook; do jq -e 'length >= 1' "$TMP_DIR/psp-$token.json" >/dev/null || fail "sem registro PSP para $token"; done
echo 'PSP registrations and inbox rows observed; only merchant HMAC and retry are asserted.'
echo 'E2E parcial; assinaturas PSP/duplicidade ainda precisam de assertions específicas. Evidências:' "$TMP_DIR"
