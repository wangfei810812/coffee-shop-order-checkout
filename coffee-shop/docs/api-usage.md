# API usage guide

Base URL: `http://localhost:8080`. Contract: `contract/openapi.yaml`. All money values are
integer minor units (USD cents in the seed). `Idempotency-Key` must be 8–128 characters.

## 1. Menu

```bash
curl -s http://localhost:8080/api/v1/menu
```

Returns currency, two categories, three sellable items with live stock, and the active
Cappuccino + Croissant 1+1 offer (`bundlePriceMinor: 700`).

## 2. Create an order

```bash
curl -s -X POST http://localhost:8080/api/v1/orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: demo-create-001' \
  -d '{"customerName":"Alex","items":[
        {"itemId":"cappuccino","quantity":2},
        {"itemId":"croissant","quantity":1}]}'
```

Expected `201`, with `subtotalMinor: 1250`, `discountMinor: 100`, `totalMinor: 1150`,
`status: PENDING_PAYMENT`, `paidAt: null`, and order number starting at `C-1001`.

Replaying the same key with the same payload returns the **identical** JSON body and does not
create a second order. Reusing the key with a different quantity or item returns
`409 IDEMPOTENCY_KEY_REUSED` and leaves the original order unchanged.

"Same payload" is semantic, not byte-level: reordered JSON keys, reordered cart lines and
undeclared fields (`clientTrace`, `items[].note`) all replay, because the key is compared over
the validated request body's declared fields. `quantity` must be a JSON integer — `2.5`, `1.0`,
`"2"` and `true` are rejected with `400 VALIDATION_ERROR` rather than coerced.

## 3. Get the order

```bash
curl -s http://localhost:8080/api/v1/orders/{orderId}
```

`200` with the current status and the frozen price snapshot. Changing the catalogue price
after creation does not affect this response. Unknown id → `404 ORDER_NOT_FOUND`.

## 4. Pay (deterministic mock)

```bash
curl -s -X POST http://localhost:8080/api/v1/orders/{orderId}/payments/mock \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: demo-pay-001' \
  -d '{"outcome":"APPROVE"}'
```

`APPROVE` → `200 APPROVED`, one atomic stock decrement and transition to `PAID` with `paidAt`.
`DECLINE` → `200 DECLINED`, order stays `PENDING_PAYMENT`, no stock movement.

Retries: same key returns the stored response; a **different** key after PAID also returns
`APPROVED` and never decrements again or rolls the order back.

## 5. Receipt

```bash
curl -s http://localhost:8080/api/v1/orders/{orderId}/receipt
```

`200` only for PAID orders. Before payment → `409 ORDER_NOT_PAID`.

## 6. Owner paid queue

```bash
curl -s http://localhost:8080/api/v1/owner/orders \
  -u owner:demo-pass-2026
```

`200` with paid orders sorted by `paidAt` ascending then `orderNumber`. Missing or wrong
credentials → `401` with `WWW-Authenticate`. `?status=PENDING_PAYMENT` → `400` (only `PAID` is
supported in this slice).

## Error shape

```json
{"code":"INSUFFICIENT_STOCK","message":"Requested quantity is not available."}
```

| code | HTTP | meaning |
|---|---|---|
| `VALIDATION_ERROR` | 400 | malformed body, missing key, out-of-range field |
| `UNSUPPORTED_ITEM` | 422 | item not in catalogue |
| `ITEM_UNAVAILABLE` | 422 | item exists but is not sellable |
| `DUPLICATE_ORDER_LINE` | 422 | same item twice in one cart |
| `ORDER_NOT_FOUND` | 404 | unknown order id |
| `UNAUTHORIZED` | 401 | owner auth required |
| `INSUFFICIENT_STOCK` | 409 | stock short at creation (advisory) or APPROVE |
| `IDEMPOTENCY_KEY_REUSED` | 409 | key reused with a different body/outcome |
| `ORDER_NOT_PAID` | 409 | receipt requested before PAID |
| `INTERNAL_ERROR` | 500 | unexpected fault only |

Rejections Spring raises before the handler runs keep their own status — `415` for a non-JSON
content type, `405` for an unsupported method, `404` for an unmapped path — and carry
`VALIDATION_ERROR`, because phase0 registers no dedicated code for them. `500 INTERNAL_ERROR` is
reserved for genuine faults, so a malformed client request never pages an on-call engineer.

## Observability

Every response echoes `X-Request-Id`. Supply your own header to correlate client logs with
server logs and the stored idempotency record. Credentials and payment secrets are never logged.
