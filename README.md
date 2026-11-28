# Coffee Shop — Order & Checkout slice

Senior backend assignment. A **modular monolith** in Java 17 / Spring Boot 3.2.2 implementing the
Order and Checkout vertical slice of a coffee shop: six contract endpoints, server-authoritative
pricing, idempotent order creation and payment, and atomic stock deduction.

Scope is deliberately narrow. Correctness, persistence, API compatibility, tests and reproducible
startup are prioritised over feature breadth. The design artefacts (contract matrix, ER model,
state machine, invariants, ADRs, oracle register) were written **before** the code and live in
[`docs/phase0/`](docs/phase0/INDEX.md).

## Repository layout

| Path | What it is |
|---|---|
| [`coffee-shop/`](coffee-shop/README.md) | The deliverable: Maven multi-module service, OpenAPI contract, tests, engineering docs |
| [`customer-demo/`](customer-demo/README.md) | Zero-dependency browser demo of the customer flow, proxies to the real API (port 3000) |
| [`owner-demo/`](owner-demo/README.md) | Owner console demo, honest about which parts are simulated (port 3001) |
| [`docs/`](docs/) | `reqs/` — the task-supplied specification, assignment, OpenAPI draft and fixtures; `phase0/` — the contract-first design set written before the code |

## Run it

```bash
cd coffee-shop
mvn clean verify                      # 92 tests; the one Testcontainers test skips without Docker
mvn -q -DskipTests install
java -jar app/target/app-1.0.0-SNAPSHOT.jar --spring.profiles.active=local
```

```bash
curl -s http://localhost:8080/actuator/health
BASE=http://localhost:8080 bash scripts/smoke.sh
```

No Docker and no external database are needed for that path: the `local` profile runs the same
Flyway migrations against H2 in PostgreSQL mode. `docker-compose.yml` brings up PostgreSQL 15 for
the production-shaped profile instead.

Then, for the demos:

```bash
cd customer-demo && npm start         # http://localhost:3000
cd owner-demo    && npm start         # http://localhost:3001
```

## What is implemented

| Endpoint | Behaviour |
|---|---|
| `GET /api/v1/menu` | Categories, sellable items, minor-unit prices, live stock, the active 1+1 offer |
| `POST /api/v1/orders` | Server-side pricing and price snapshot; `Idempotency-Key` required |
| `GET /api/v1/orders/{id}` | Status, price breakdown, `paidAt`; no command history leaked |
| `POST /api/v1/orders/{id}/payments/mock` | Deterministic APPROVE / DECLINE; APPROVE is transactional |
| `GET /api/v1/orders/{id}/receipt` | Receipt; `409 ORDER_NOT_PAID` until the order is paid |
| `GET /api/v1/owner/orders` | Paid queue, `paidAt ASC` with a stable tie-breaker, HTTP Basic |

## Design decisions worth a look

- **Idempotency is semantic, not byte-level.** Creation and payment each scope a key, the request is
  bound to the generated DTO, validated, then canonicalised (sorted keys, lines ordered by
  `itemId`, quantities kept paired) and hashed with SHA-256. The stored response is replayed
  verbatim, so a reordered-but-equivalent payload neither duplicates an order nor reports a conflict.
- **Stock moves in one place.** Only the APPROVE transaction decrements stock — optimistic lock plus
  a `CHECK (stock >= 0)` backstop. Creation performs an advisory read that can return `409`
  without ever writing inventory; DECLINE is non-destructive by construction.
- **PAID is absorbing.** Two states only, no transitions out of `PAID`; any later payment attempt on
  a paid order is an `APPROVED` no-op for every key.
- **Money is integer minor units.** No floating point anywhere; the price snapshot is frozen at
  creation so later catalogue changes cannot rewrite history.
- **Dependencies point downward only.** `app → {catalog, orders, payment, owner} → common`, with an
  `api` module holding contract-generated DTOs that only the adapter layer may see.

## Test evidence

`mvn clean verify` — **92 tests, 0 failures, 0 errors, 1 skipped** (Testcontainers, needs a Docker
daemon). The suite spans pure-domain unit tests, service and persistence tests against a real
database (including the last-item race), MockMvc API tests for every status code in the contract,
and real-HTTP end-to-end tests that execute the eleven oracles one by one. Both demos ship smoke
scripts that drive their endpoints through the running service.

The full run record, the oracle register, and the defects each test was written to catch are in
[`coffee-shop/docs/verification-report.md`](coffee-shop/docs/verification-report.md).

## Documentation map

| Document | Contents |
|---|---|
| [`coffee-shop/README.md`](coffee-shop/README.md) | Module map, contract generation, quick start, configuration |
| [`design-note.md`](coffee-shop/docs/design-note.md) | Decisions and trade-offs, diagrams, limitations |
| [`verification-report.md`](coffee-shop/docs/verification-report.md) | Commands, oracle register, test breakdown, audit trail |
| [`api-usage.md`](coffee-shop/docs/api-usage.md) | Sample requests and the stable error-code register |
| [`demo-guide.md`](coffee-shop/docs/demo-guide.md) | Pre-flight, five-minute walkthrough |
| [`docker-log-troubleshooting.md`](coffee-shop/docs/docker-log-troubleshooting.md) | Request-id based log diagnosis |
| [`docs/phase0/INDEX.md`](docs/phase0/INDEX.md) | Reading order for the contract-first design set |
