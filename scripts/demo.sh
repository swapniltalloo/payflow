#!/usr/bin/env bash
# Walks through the whole payment lifecycle against a running PayFlow.
# Usage: BASE_URL=http://localhost:8080 MOCK_WEBHOOK_SECRET=... ./scripts/demo.sh   (Windows: run in Git Bash)
set -euo pipefail

BASE_URL=${BASE_URL:-http://localhost:8080}
SECRET=${MOCK_WEBHOOK_SECRET:-payflow-dev-mock-webhook-secret-2026}
RUN_ID="$(date +%s)-$RANDOM"

# call METHOD PATH EXPECTED_STATUS [BODY] [HEADER...]; prints the response body
call() {
  local method=$1 path=$2 expected=$3 body=${4:-}
  shift $(($# < 4 ? $# : 4))
  local args=(-sS -X "$method" -H 'Content-Type: application/json' -w '\n%{http_code}')
  [[ -n ${TOKEN:-} ]] && args+=(-H "Authorization: Bearer $TOKEN")
  for header in "$@"; do args+=(-H "$header"); done
  [[ -n $body ]] && args+=(-d "$body")
  local output status
  output=$(curl "${args[@]}" "$BASE_URL$path")
  status=${output##*$'\n'}
  if [[ $status != "$expected" ]]; then
    echo "FAILED: $method $path returned $status, expected $expected: ${output%$'\n'*}" >&2
    exit 1
  fi
  echo "${output%$'\n'*}"
}
field() { sed -E "s/.*\"$1\":\"?([^\",}]*).*/\1/"; }
step() { printf '\n== %s\n' "$1"; }

step "Register a merchant"
TOKEN=$(call POST /api/v1/auth/register 201 \
  "{\"name\":\"Demo Shop\",\"email\":\"demo-$RUN_ID@example.com\",\"password\":\"DemoPass123\"}" | field token)
echo "got a JWT"

step "Create a payment of INR 499.00, then repeat the request with the same key"
BODY='{"amount":49900,"currency":"INR"}'
PAYMENT=$(call POST /api/v1/payments 201 "$BODY" "Idempotency-Key: pay-$RUN_ID" | field id)
REPLAY=$(call POST /api/v1/payments 200 "$BODY" "Idempotency-Key: pay-$RUN_ID" | field id)
[[ $PAYMENT == "$REPLAY" ]] && echo "same payment both times: $PAYMENT"

step "Start the payment at the gateway"
ORDER=$(call POST "/api/v1/payments/$PAYMENT/initiate" 200 | field gatewayOrderId)
echo "gateway order: $ORDER"

step "Forged webhook is rejected, signed webhook settles the payment"
EVENT="{\"eventId\":\"evt-$RUN_ID\",\"eventType\":\"payment.succeeded\",\"gatewayOrderId\":\"$ORDER\",\"amount\":49900,\"currency\":\"INR\"}"
call POST /api/v1/webhooks/mock 401 "$EVENT" "X-Webhook-Signature: forged" >/dev/null
SIGNATURE=$(printf '%s' "$EVENT" | openssl dgst -sha256 -hmac "$SECRET" | sed 's/^.* //')
call POST /api/v1/webhooks/mock 200 "$EVENT" "X-Webhook-Signature: $SIGNATURE"
call GET "/api/v1/payments/$PAYMENT" 200 | field status

step "Partial refund, then an over-refund that must fail"
call POST "/api/v1/payments/$PAYMENT/refunds" 201 '{"amount":15000,"reason":"Item returned"}' "Idempotency-Key: ref-$RUN_ID" | field status
call POST "/api/v1/payments/$PAYMENT/refunds" 409 '{"amount":40000}' | field message

step "Ledger balance (expected 34900)"
BALANCE=$(call GET /api/v1/ledger/balances 200 | field availableBalance)
echo "$BALANCE"
[[ $BALANCE == 34900 ]] || { echo "FAILED: unexpected balance" >&2; exit 1; }

printf '\nAll steps passed.\n'
