# Coffee Shop — Customer Demo

A small, dependency-free demo project that simulates a customer ordering coffee. It is meant for
live interviews: the browser UI exercises **all customer-facing endpoints** of the
`../coffee-shop` backend and shows every API call with its `X-Request-Id`.

The owner paid-queue endpoint is intentionally **not** included — this project stays in the
customer boundary.

## Architecture

```mermaid
flowchart LR
    B[Browser<br/>customer UI] -->|same-origin /api/*| P[Node proxy<br/>localhost:3000]
    P -->|HTTP + X-Request-Id| A[Coffee Shop API<br/>localhost:8080]
    P -. static HTML/CSS/JS .-> B
```

Why a proxy: the Spring Boot service does not enable CORS, and a browser page opened from another
origin would be blocked. The tiny Node server serves the static UI and forwards `/api/*` to the
backend. No npm packages are required.

## Customer endpoints covered

| Step | Endpoint | What the demo proves |
|---|---|---|
| 1 | `GET /api/v1/menu` | items, categories, live stock and the active 1+1 offer |
| 2 | `POST /api/v1/orders` | server-authoritative pricing and CREATE idempotency |
| 3 | `GET /api/v1/orders/{id}` | current state and frozen price snapshot |
| 4 | `POST /api/v1/orders/{id}/payments/mock` | DECLINE no-op, APPROVE atomic transition, PAID absorbing state |
| 5 | `GET /api/v1/orders/{id}/receipt` | 409 before payment, 200 with matching totals after payment |

Order and receipt cards render every frozen line using `nameSnapshot`, `unitPriceMinor`,
`quantity` and `lineTotalMinor`, and show `subtotalMinor`, `discountMinor` and `totalMinor`
in both formatted currency and raw minor units.

## Prerequisites

- Node.js 18 or newer (verified on Node 22).
- A running `coffee-shop` backend. The local H2 profile is enough:

```bash
# terminal 1 — from ../coffee-shop
mvn -q -DskipTests install
java -jar app/target/app-1.0.0-SNAPSHOT.jar --spring.profiles.active=local
```

Windows PowerShell 5.1:

```powershell
cd ..\coffee-shop
mvn -q -DskipTests install
java -jar app\target\app-1.0.0-SNAPSHOT.jar --spring.profiles.active=local
```

## Start the demo

```bash
# terminal 2 — from this directory
npm start
# open http://localhost:3000
```

PowerShell:

```powershell
cd ..\customer-demo
npm start
# open http://localhost:3000
```

Configuration (all optional):

| Variable | Default | Purpose |
|---|---|---|
| `COFFEE_API_BASE` | `http://localhost:8080` | backend base URL |
| `DEMO_PORT` | `3000` | demo server port |

Bash example with a non-default backend port:

```bash
COFFEE_API_BASE=http://localhost:18080 DEMO_PORT=3001 npm start
```

PowerShell example:

```powershell
$env:COFFEE_API_BASE = "http://localhost:18080"
$env:DEMO_PORT = "3001"
npm start
```

## Five-minute interviewer script

1. **Load the menu.** Point out the active Cappuccino + Croissant offer and that stock is live.
2. **Build the basket.** Set name `Alex`, add 2 Cappuccino and 1 Croissant. The estimate shows
   `1150` total with `100` discount, but say explicitly that the server is authoritative.
3. **Place the order.** Observe `201`, `PENDING_PAYMENT`, frozen line prices and the generated
   CREATE key.
4. **Replay the same key.** The response is byte-identical and no second order is created.
5. **Request the receipt early.** Get `409 ORDER_NOT_PAID` — state is enforced, not assumed.
6. **Pay DECLINE.** Order stays `PENDING_PAYMENT`; no stock is consumed.
7. **Pay APPROVE.** Order becomes `PAID`, `paidAt` appears, receipt now returns `200`.
8. **Retry APPROVE with a new key.** Outcome is still `APPROVED`, `paidAt` and version do not
   change — demonstrates the absorbing PAID state.
9. **Open the API activity panel.** Pick any request id, then grep the backend log:
   `grep <requestId> logs/coffee-shop.log`. The same id appears in `http_request` and in the
   idempotency record.

## Second round after modifying the order

The backend has no order-edit endpoint: lines are frozen at creation and PAID is terminal. The
demo therefore treats a "modified order" as a **new order**, and the UI makes that boundary
explicit:

1. Click **Clone into cart** on the order card (or **Start new round** if you want to keep the
   current cart). Frozen lines are copied into the cart, the round badge increments, both
   idempotency keys rotate, and a `Round N` divider is inserted into the API activity panel.
2. Change the customer name or any quantity. The **Reuse key (expect 409)** button appears
   because the current payload no longer matches the payload stored for the last CREATE key.
3. Click it to demonstrate `IDEMPOTENCY_KEY_REUSED` — the server refuses to silently reuse a
   key for a different body.
4. Click **Place order** with the fresh key. A new order is created with its own frozen prices;
   the previous order is still visible in the log with its own request ids.
5. Pay and fetch the receipt for the new order. Compare the two rounds in the activity panel.

Both idempotency-key inputs are editable and are read on every request, so you can also type a
specific key to replay a known scenario. Order cards state that lines are frozen; after PAID they
additionally state that the state is terminal.

## Command-line smoke check

Runs the same happy path plus negative cases directly against the backend (not through the proxy):

```bash
npm run smoke
# or with a custom backend:
COFFEE_API_BASE=http://localhost:18080 npm run smoke
```

Expected final line:

```text
CUSTOMER API SMOKE OK — N checks, 5 customer endpoints covered, 2 rounds.
```

The script uses quantities `1 + 1` in round 1 and `2 + 1` in round 2, so it can be repeated
several times before stock runs low. Round 2 deliberately reuses the round-1 CREATE key with a
changed payload to assert `IDEMPOTENCY_KEY_REUSED`, then creates a second order with a fresh key
and verifies its pricing and receipt. It asserts pricing from the live menu rather than
hard-coded values.

## Troubleshooting

- **`DEMO_UPSTREAM_ERROR` / API status stays red** — the backend is not running, or
  `COFFEE_API_BASE` points to the wrong port. Check `/actuator/health` on the backend.
- **Port 3000 already in use** — set `DEMO_PORT=3001`.
- **CORS error in the browser** — you opened `public/index.html` directly with `file://`.
  Start `npm start` and use `http://localhost:3000` so calls stay same-origin.
- **409 `INSUFFICIENT_STOCK` after many demos** — restart the backend with the `local` profile
  to reseed stock, or lower the quantity in the UI.

## Files

```text
customer-demo/
├── README.md
├── package.json
├── server.mjs              # static server + /api proxy, logs each call
├── scripts/smoke.mjs       # dependency-free API smoke check
└── public/
    ├── index.html          # customer UI
    ├── app.js              # state machine + API activity log
    └── styles.css
```
