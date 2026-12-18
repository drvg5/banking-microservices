#!/usr/bin/env bash
# End-to-end happy path + failure cases through the gateway. Requires: curl, jq.
set -euo pipefail
G=${GATEWAY:-http://localhost:8080}
J='Content-Type: application/json'
key() { echo "$1-$(date +%s%N)"; }

# Stage 2: transfers are async (202 + PENDING). Poll until the transaction reaches a final state.
wait_tx() {
  for _ in $(seq 1 60); do
    local tx; tx=$(curl -sf "$G/api/transactions/$1")
    [ "$(jq -r .status <<<"$tx")" != "PENDING" ] && { jq -c '{status,failureReason}' <<<"$tx"; return; }
    sleep 0.5
  done
  echo "still PENDING after 30s: $1" >&2; return 1
}

echo "== create customer"
CID=$(curl -sf -XPOST "$G/api/customers" -H "$J" \
  -d "{\"firstName\":\"Jane\",\"lastName\":\"Doe\",\"email\":\"jane+$(date +%s%N)@bank.com\"}" | jq -r .id)
echo "customer $CID"

echo "== open two accounts"
A1=$(curl -sf -XPOST "$G/api/accounts" -H "$J" -d "{\"customerId\":\"$CID\",\"type\":\"CHECKING\",\"currency\":\"USD\"}" | jq -r .id)
A2=$(curl -sf -XPOST "$G/api/accounts" -H "$J" -d "{\"customerId\":\"$CID\",\"type\":\"SAVINGS\",\"currency\":\"USD\"}" | jq -r .id)

echo "== deposit 100 into checking"
curl -sf -XPOST "$G/api/transactions/deposits" -H "$J" -H "Idempotency-Key: $(key dep)" \
  -d "{\"accountId\":\"$A1\",\"amount\":100}" | jq -c '{type,status,amount}'

echo "== transfer 30 checking -> savings (expect HTTP 202 + PENDING), then replay the same Idempotency-Key"
T=$(key tr)
BODY="{\"fromAccountId\":\"$A1\",\"toAccountId\":\"$A2\",\"amount\":30,\"currency\":\"USD\"}"
RESP=$(curl -s -w '\n%{http_code}' -XPOST "$G/api/transactions/transfers" -H "$J" -H "Idempotency-Key: $T" -d "$BODY")
TID=$(head -1 <<<"$RESP" | jq -r .id)
echo "HTTP $(tail -1 <<<"$RESP") $(head -1 <<<"$RESP" | jq -c '{id,status}')"
echo "outcome: $(wait_tx "$TID")"
curl -sf -XPOST "$G/api/transactions/transfers" -H "$J" -H "Idempotency-Key: $T" -d "$BODY" | jq -c '{id,status}'

echo "== overdraft attempt (accepted, then expect FAILED)"
OD=$(curl -sf -XPOST "$G/api/transactions/transfers" -H "$J" -H "Idempotency-Key: $(key od)" \
  -d "{\"fromAccountId\":\"$A1\",\"toAccountId\":\"$A2\",\"amount\":500,\"currency\":\"USD\"}" | jq -r .id)
wait_tx "$OD"

echo "== balances (expect 70 and 30)"
curl -sf "$G/api/accounts/$A1" | jq -r .balance
curl -sf "$G/api/accounts/$A2" | jq -r .balance

echo "== internal credit endpoint via gateway (expect 403)"
curl -s -o /dev/null -w '%{http_code}\n' -XPOST "$G/api/accounts/$A1/credit" -H "$J" -d '{"amount":1000}'

echo "== notifications for checking (expect 3: deposit, sent, failed). Built from Kafka events."
sleep 1
curl -sf "$G/api/notifications?accountId=$A1" | jq -r '.[].message'
