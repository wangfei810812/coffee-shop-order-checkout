# Design notes — the questions this design has to answer

This document collects the design questions the assignment and the specification raise, and
records how the implementation answers each one. It is written in English to match the code and
the contract. It is organised around four properties of the delivered slice:

| Property | Where it is answered |
|---|---|
| Starts without hand-holding | `StartupGuard`, `AppStartupProperties`, packaged-jar single command, pre-flight in `demo-guide.md` |
| Engineering beyond the happy path | `X-Request-Id` filter + MDC + idempotency record, with a precise distinction from `Idempotency-Key` |
| Clear responsibility boundaries, owned trade-offs | `design-note.md` §2–§5, the terms table and the decision template below |
| Reasoning that can be followed end to end | The five-part template below; one diagram per complex topic; the demo script |

## 1. How decisions are stated

> **Conclusion → Constraints → Options → Choice → Cost & mitigation → Validation**

Example (where to deduct stock):

> **Conclusion:** inventory is deducted only in the APPROVE transaction; creation performs an
> advisory read. **Constraints:** a decline must be non-destructive, and APPROVE must be atomic.
> **Options:** (a) reserve at creation, (b) deduct at payment. **Choice:** (b), because
> reservation adds a new state and an expiry/compensation mechanism that this slice does not
> need. **Cost:** the user learns about a stock-out late, and a real async provider opens a
> "money captured but stock insufficient" window; mitigated here by the advisory check and
> in production by reservation or reconciliation (ADR-006). **Validation:** O05 proves a decline
> leaves stock unchanged; O06 proves exactly one decrement; O07 proves the last-item race.

## 2. Terms, precisely defined

| Term | Precise meaning in this system | Common confusion to avoid |
|---|---|---|
| Transaction atomicity | All of lock → decrement → PAID → success command commit together, or none do | Atomicity is not the same as isolation |
| Isolation | `READ_COMMITTED` plus row locks; controls what concurrent transactions observe | Isolation is not "the transaction is fast" |
| Idempotency | Same key + same canonical payload returns the stored response; no second effect | Not the same as exactly-once delivery |
| Idempotency-Key vs X-Request-Id | Key survives retries (business intent); request id changes per HTTP call (observability) | Do not call both a "tracking id" |
| Optimistic vs pessimistic locking | Chose pessimistic `FOR UPDATE`; optimistic CAS would need retry loops and can starve | Lock choice is a throughput/complexity trade-off, not correctness religion |
| 400 vs 422 | 400 = structure/constraint; 422 = semantically invalid but well-formed | Unknown `itemId` is 422, not 404 |
| 401 vs 403 | 401 = authentication missing/invalid, with challenge; 403 = authenticated but forbidden. This slice only uses 401 | Do not say 403 for a missing Basic header |
| 409 vs 500 | 409 = known business conflict; 500 = unexpected fault only | A stock shortage is 409, never 500 |
| Price snapshot | Values copied into `order_line` at creation; reads never join live prices | A changed catalogue does not mutate old orders |
| Modular monolith | One deployable, one DB, strict downward module dependencies | Not a distributed system; no service boundary crossing |

## 3. Design questions and their answers

### Q1. Why can APPROVE not double-decrement?
Four independent guards (see `design-note.md` §4): state-machine decision, row locks on order and
inventory in deterministic order, conditional `UPDATE ... WHERE stock >= qty` with row-count
check, and a database `CHECK (stock >= 0)`. The success command is inserted in the same
transaction, so a crash before commit leaves no partial effect. After PAID, both the key layer
and the state guard independently produce a harmless no-op. Evidence: O06, O07.

### Q2. Two customers want the last croissant — what exactly happens?
Both transactions lock different order rows, then contend for the same `menu_item` row. The
first decrements to zero, transitions to PAID and commits; the second acquires the lock, sees
insufficient stock, receives 409 and rolls back with no state change. Locking inventory in
sorted item-id order prevents a deadlock when baskets overlap in different orders. Evidence:
O07 uses a `CountDownLatch`, not `sleep`.

### Q3. Why is stock not reserved at order creation?
Reservation would make DECLINE non-destructive only with a reservation state plus expiry, adding
a third state and compensation logic. The assignment's state machine has two states; correctness
is easier to demonstrate with a single authoritative check at payment. The cost and the migration
path are recorded in ADR-006 rather than left implicit.

### Q4. How does idempotency work with a different key after PAID?
The key layer handles same-key replays. The state guard handles different keys: once the order
is PAID, `PaymentStateMachine.decide` returns APPROVED with `shouldTransition=false`, so no
lock, no decrement, no version increment. This is required by the spec and is why PAID is
absorbing. A late DECLINE also resolves to APPROVED rather than rolling back.

### Q5. How would mock payments move to a real async provider?
Add `PAYMENT_INITIATED`/`EXPIRED` states, make the webhook idempotent by provider event id with a
unique constraint and signature verification, handle out-of-order and at-least-once delivery,
move the stock transition into the callback transaction, add reconciliation for timeouts. The
hard trade-off: money may be captured before local stock is checked, so either stock is reserved
before payment is initiated, or a refund compensates. This is the price of ADR-001.

### Q6. Why a modular monolith and not microservices?
Atomic stock decrement and the PAID transition belong in one transaction; splitting them
requires a saga and eventual consistency. A monolith keeps the invariant cheap and testable.
Cost: deployment coupling and discipline to avoid cross-module writes. Maven module dependencies
are strictly downward as a structural guard.

### Q7. Why are the tests considered effective?
They assert business outcomes, not implementation details: version exactly 1, stock exactly
decremented once, byte-identical replay, one PAID row after a race. Negative tests assert zero
orders and zero success commands after failures. The E2E layer uses a real HTTP server plus a
separate DB connection. Known gaps are listed rather than hidden: no sustained-load isolation
tuning and no real-PostgreSQL run locally.

### Q8. What would change with more time?
A reservation state for real async payment; `event_outbox` for audit and webhook consumption; a
configurable TTL for idempotency records; contract tests generated from `openapi.yaml`; and a
load test to validate the lock strategy under contention. Ordered by risk, not novelty.

### Q9. A receipt is reported wrong — how is it diagnosed?
Start with `X-Request-Id`: one `http_request` line gives method, path, status and latency, and the
same id is stored in `idempotency_record.request_id`. Then follow `orderId`/`idemScope`/`idemKey`
in MDC to `order_created` and `payment_approved` to verify the commit happened and see the exact
version/paidAt. A `payment_noop_after_paid` line explains a retry with a different key; a
`payment_stock_shortage` WARN explains a 409. Business errors carry the stable code without a
stack trace; only unexpected failures carry a stack. Credentials, headers, query strings and
bodies are never logged, so debugging cannot become a data leak.

## 4. Responsibility boundaries — one sentence per layer

- `app`: HTTP translation, authentication filter, correlation, exception mapping, wiring.
- `orders`: order aggregate, price snapshot, create/pay orchestration, idempotency record.
- `payment`: deterministic outcome enumeration, state-machine decision, approval transaction.
- `catalog`: menu read model and inventory operations under lock.
- `owner`: credential verification and paid-queue read model.
- `common`: money arithmetic, stable error codes, canonicalization, MDC helper — no Spring/JDBC
  dependencies (only the SLF4J API).

## 5. Verification checklist

- [ ] `mvn clean verify` from a clean checkout: 92 tests, 1 skipped (Testcontainers).
- [ ] Start the packaged jar with `--spring.profiles.active=local`; health UP in under 10s.
- [ ] Run `scripts/smoke.sh`; final line `SMOKE OK`.
- [ ] The five-part explanation for "where stock is deducted" is written down: §1 here, ADR-001.
- [ ] The state machine and its four guards are diagrammed: `03-state-machine.md`, `design-note.md` §4.
- [ ] The `Idempotency-Key` / `X-Request-Id` distinction is stated in one sentence: §2 here, `05` §5.
- [ ] One order is traceable across `http_request` → `order_created` → `payment_approved` by request id: `LoggingIntegrationTest`.
- [ ] Three explicitly unimplemented items are listed: `06` §4, README Limitations.

## 6. Scope and honesty

- `NOT_RUN` means not run: the PostgreSQL test self-skips without Docker and is never reported as passing.
- Local persistent H2 state does not prove a real business event occurred.
- Basic auth is a local demo shortcut, not a production security control.
- Optional extensions were not traded away against the required tests.
