# Coffee Shop — Owner Console Demo

A dependency-free demo project for the owner side of the `../coffee-shop` case study. It gives an
interviewer a visible console for catalogue/inventory operations and order queries, while keeping
the assessment boundary honest about what the real backend does and does not implement.

## What is real and what is simulated

| Area | Endpoint | Source | Auth |
|---|---|---|---|
| Session | `GET /api/owner/session` | Demo server | Owner Basic |
| Catalog read | `GET /api/owner/catalog` | Backend `GET /api/v1/menu` snapshot + local overlay | Owner Basic |
| Price/stock/availability edit | `PATCH /api/owner/catalog/{itemId}` | **Simulated overlay** | Owner Basic |
| Stock adjustment | `POST /api/owner/catalog/{itemId}/stock` | **Simulated overlay** | Owner Basic |
| Order search | `GET /api/owner/orders` | Simulated orders + real PAID queue | Owner Basic |
| Order lookup | `GET /api/owner/orders/{id}` | Simulated first, then backend `GET /api/v1/orders/{id}` | Owner Basic |
| Create demo order | `POST /api/owner/demo/orders` | **Simulated data generator** | Owner Basic |
| Simulate payment | `POST /api/owner/demo/orders/{id}/pay` | **Simulated overlay** | Owner Basic |
| API activity | `GET /api/owner/activity` | Demo server | Owner Basic |
| Menu | `GET /api/v1/menu` | **Real backend proxy** | none |
| Paid queue | `GET /api/v1/owner/orders` | **Real backend proxy** | forwarded Basic |

The reference backend only exposes `GET /api/v1/owner/orders` for the owner role. It has no
catalogue write endpoint and no order-search endpoint. This project therefore keeps those flows in
a clearly labelled in-process overlay. **Nothing here writes to the coffee-shop database.** If the
interviewer asks for persistence, the honest next step is to add owner endpoints to the backend.

## Architecture

```mermaid
flowchart LR
    B[Browser<br/>owner console] -->|same-origin /api/*| P[Node demo server<br/>localhost:3001]
    P -->|real proxy| A[Coffee Shop API<br/>localhost:8080]
    P -->|in-memory overlay| S[(Catalog + demo orders)]
    P -. static HTML/CSS/JS .-> B
```

Why a proxy: the Spring Boot service does not enable CORS, and the browser page would otherwise be
blocked. The tiny Node server serves the static UI, forwards real endpoints, implements the
simulated owner APIs and logs every call with status, latency and `X-Request-Id`.

## Prerequisites

- Node.js 18 or newer (verified on Node 22).
- A running `coffee-shop` backend is recommended for the two real proxies. The console still opens
  with a built-in fallback catalogue if the backend is offline.

Start the backend from `../coffee-shop`:

```bash
mvn -q -DskipTests install
java -jar app/target/app-1.0.0-SNAPSHOT.jar --spring.profiles.active=local
```

PowerShell:

```powershell
cd ..\coffee-shop
mvn -q -DskipTests install
java -jar app\target\app-1.0.0-SNAPSHOT.jar --spring.profiles.active=local
```

## Start the demo

```bash
cd owner-demo
npm start
# open http://localhost:3001
```

PowerShell:

```powershell
cd ..\owner-demo
npm start
# open http://localhost:3001
```

Configuration (all optional):

| Variable | Default | Purpose |
|---|---|---|
| `COFFEE_API_BASE` | `http://localhost:8080` | real backend base URL |
| `DEMO_PORT` | `3001` | demo server port |
| `OWNER_USER` | `owner` | username accepted by the demo server |
| `OWNER_PASSWORD` | `demo-pass-2026` | password accepted by the demo server |
| `OWNER_DEMO_BASE` | `http://localhost:3001` | target used by the smoke script |

Bash example with non-default ports:

```bash
COFFEE_API_BASE=http://localhost:18082 DEMO_PORT=3002 npm start
OWNER_DEMO_BASE=http://localhost:3002 npm run smoke
```

PowerShell example:

```powershell
$env:COFFEE_API_BASE = "http://localhost:18082"
$env:DEMO_PORT = "3002"
npm start
```

The demo owner credentials match the backend seed and are for local demonstration only. The UI
pre-fills them; never reuse them outside this project.

## Five-minute interviewer script

1. **Connect.** Press *Connect*. The *Backend* card should say `reachable` and *Catalog source*
   should say `upstream`. Point out that the catalog snapshot came from the real menu endpoint.
2. **Change a price and stock.** Set Cappuccino price to `555` and stock to `7`, press *Save*.
   Show the `PATCH /api/owner/catalog/cappuccino` row in the activity panel and the version
   increment. Say explicitly: this is a local overlay until owner write endpoints exist.
3. **Restock.** Press `+5` on Croissant. Show the `stock_adjusted` event and the new stock value.
4. **Simulate an order.** Open *Simulate a new order*, set Cappuccino `1` and Croissant `1`, submit.
   The total should equal the active bundle price because pricing uses the edited overlay.
5. **Query orders.** Filter by status `PENDING_PAYMENT` and customer `Taylor` (or the name you
   used). Open the row to see the frozen price snapshot and line totals.
6. **Approve payment.** Press *Mark paid (demo)*. Stock drops by one per line, status becomes
   `PAID`, and a second APPROVE becomes a no-op. This mirrors the backend's PAID absorbing state.
7. **Show the real paid queue.** The *Real paid queue* card counts orders from the proxied
   `GET /api/v1/owner/orders`. Pick a request id from the activity panel and grep the backend log:
   `grep <requestId> logs/coffee-shop.log`.
8. **Negative case.** Clear the password and press *Connect* — or run the smoke script — to show
   `401 UNAUTHORIZED` with a `WWW-Authenticate` challenge.

## Command-line smoke check

With the demo server running:

```bash
npm run smoke
# or with a custom port:
OWNER_DEMO_BASE=http://localhost:3002 npm run smoke
```

Expected final line:

```text
OWNER API SMOKE OK — N checks, 9 simulated owner endpoints, 2 real proxies covered.
```

The script covers auth rejection, session, catalog read/PATCH, stock +/− adjustments, simulated
order creation, order query/lookup, DECLINE no-op, APPROVE transition and replay, real menu proxy,
real paid-queue proxy, activity correlation, three negative cases and overlay restoration.

## Troubleshooting

- **`DEMO_UPSTREAM_ERROR` in the activity panel** — the backend is not running or `COFFEE_API_BASE`
  is wrong. Check `/actuator/health` on the backend. The catalog falls back to seed values.
- **`401 UNAUTHORIZED` unexpectedly** — the demo server checks `OWNER_USER`/`OWNER_PASSWORD`, not
  the browser input history. Re-type `owner` / `demo-pass-2026` or set matching env variables.
- **Port 3001 already in use** — set `DEMO_PORT=3002`.
- **CORS error in the browser** — you opened `public/index.html` with `file://`. Start `npm start`
  and use `http://localhost:3001` so calls stay same-origin.
- **Paid queue shows 0 orders / real orders are missing from search** — first check that
  `COFFEE_API_BASE` points to the **same backend JVM** the customer demo used. With the `local`
  profile every JVM has its own in-memory H2 database, so a backend on 18086 does not see orders
  created against 8080. Check both:
  `curl -u owner:demo-pass-2026 http://<backend>:<port>/api/v1/owner/orders` and the
  `apiBase=` value in the owner-demo startup log. Restart the demo with the correct base URL, for
  example `COFFEE_API_BASE=http://localhost:8080 npm start`. If the queue is genuinely empty, use
  the customer demo to pay one order, or use the simulated order flow in this console.

## Files

```text
owner-demo/
├── README.md
├── package.json
├── server.mjs              # static server + real proxies + simulated owner APIs
├── scripts/smoke.mjs       # dependency-free owner API smoke check
└── public/
    ├── index.html          # owner console UI
    ├── app.js              # API client, state and activity log
    └── styles.css
```
