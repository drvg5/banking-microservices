#!/usr/bin/env bash
# End-to-end happy path + failure cases through the gateway. Requires: curl, jq.
set -euo pipefail
G=${GATEWAY:-http://localhost:8080}
J='Content-Type: application/json'
key() { echo "$1-$(date +%s%N)"; }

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

echo "== transfer 30 checking -> savings, then replay the same Idempotency-Key"
T=$(key tr)
curl -sf -XPOST "$G/api/transactions/transfers" -H "$J" -H "Idempotency-Key: $T" \
  -d "{\"fromAccountId\":\"$A1\",\"toAccountId\":\"$A2\",\"amount\":30}" | jq -c '{id,status}'
curl -sf -XPOST "$G/api/transactions/transfers" -H "$J" -H "Idempotency-Key: $T" \
  -d "{\"fromAccountId\":\"$A1\",\"toAccountId\":\"$A2\",\"amount\":30}" | jq -c '{id,status}'

echo "== overdraft attempt (expect FAILED)"
curl -sf -XPOST "$G/api/transactions/transfers" -H "$J" -H "Idempotency-Key: $(key od)" \
  -d "{\"fromAccountId\":\"$A1\",\"toAccountId\":\"$A2\",\"amount\":500}" | jq -c '{status,failureReason}'

echo "== balances (expect 70 and 30)"
curl -sf "$G/api/accounts/$A1" | jq -r .balance
curl -sf "$G/api/accounts/$A2" | jq -r .balance

echo "== internal credit endpoint via gateway (expect 403)"
curl -s -o /dev/null -w '%{http_code}\n' -XPOST "$G/api/accounts/$A1/credit" -H "$J" -d '{"amount":1000}'
