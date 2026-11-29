#!/usr/bin/env bash
# End-to-end smoke against a running service (local profile).
# Usage: BASE=http://localhost:8080 bash scripts/smoke.sh
set -euo pipefail

BASE="${BASE:-http://localhost:8080}"
# Windows base64/Python write CRLF to a pipe. `$(...)` keeps the CR, and a CR in
# a URL makes curl reject it as a bad path, so strip it at the boundary.
OWNER_AUTH="Basic $(printf 'owner:demo-pass-2026' | base64 | tr -d '\r')"

echo "== health =="
curl -fsS "$BASE/actuator/health"; echo

echo "== menu =="
curl -fsS "$BASE/api/v1/menu" | python -c "import json,sys; d=json.load(sys.stdin); print('items',len(d['items']),'offers',len(d['comboOffers']),'currency',d['currency'])"

echo "== create order =="
CREATE=$(curl -fsS -X POST "$BASE/api/v1/orders" \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: smoke-create-001' \
  -d '{"customerName":"Alex","items":[{"itemId":"cappuccino","quantity":2},{"itemId":"croissant","quantity":1}]}')
echo "$CREATE" | python -c "import json,sys; d=json.load(sys.stdin); print('id',d['id'],'total',d['totalMinor'],'discount',d['discountMinor'])"
# sys.stdout.write avoids the CRLF that Windows `print()` emits into a pipe.
ORDER_ID=$(echo "$CREATE" | python -c "import json,sys; sys.stdout.write(json.load(sys.stdin)['id'])")

echo "== pay =="
curl -fsS -X POST "$BASE/api/v1/orders/$ORDER_ID/payments/mock" \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: smoke-pay-001' \
  -d '{"outcome":"APPROVE"}' | python -c "import json,sys; d=json.load(sys.stdin); print(d['outcome'], d['order']['status'], d['order']['paidAt'])"

echo "== receipt =="
curl -fsS "$BASE/api/v1/orders/$ORDER_ID/receipt" | python -c "import json,sys; d=json.load(sys.stdin); print(d['orderNumber'], d['totalMinor'], d['paidAt'])"

echo "== owner queue =="
curl -fsS "$BASE/api/v1/owner/orders" -H "Authorization: $OWNER_AUTH" \
  | python -c "import json,sys; print('paid orders', len(json.load(sys.stdin)['orders']))"

echo "SMOKE OK"
