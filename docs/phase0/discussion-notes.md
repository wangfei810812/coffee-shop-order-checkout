# Interview preparation — Senior Backend

This document turns the implementation into material for the 60-minute discussion. It is
written in English because the discussion is likely to be conducted in English. It directly
targets the four observations from the reference feedback:

| Feedback | Countermeasure in this repository |
|---|---|
| Demo failed to start for lack of configuration | `StartupGuard`, `AppStartupProperties`, packaged-jar single command, pre-flight in `demo-guide.md` |
| Familiar with the code; added a Tracking ID showed engineering sense | `X-Request-Id` filter + MDC + idempotency record, with a precise distinction from `Idempotency-Key` |
| Vague on fundamentals and responsibility boundaries; shallow trade-off discussion | `design-note.md` §2–§5, this document's term cards and five-part answers |
| Weak communication; answers not well organised | The five-part template below; one diagram per complex topic; rehearsed demo script |

## 1. Answer template — use it for every design question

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

## 2. Term cards — say these precisely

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

## 3. Predicted deep questions and answer skeletons

### Q1. Walk me through APPROVE and why it cannot double-decrement.
Four independent guards (see `design-note.md` §4): state-machine decision, row locks on order and
inventory in deterministic order, conditional `UPDATE ... WHERE stock >= qty` with row-count
check, and a database `CHECK (stock >= 0)`. The success command is inserted in the same
transaction, so a crash before commit leaves no partial effect. After PAID, both the key layer
and the state guard independently produce a harmless no-op. Evidence: O06, O07.

### Q2. Two customers want the last croissant. What exactly happens?
Both transactions lock different order rows, then contend for the same `menu_item` row. The
first decrements to zero, transitions to PAID and commits; the second acquires the lock, sees
insufficient stock, receives 409 and rolls back with no state change. Locking inventory in
sorted item-id order prevents a deadlock when baskets overlap in different orders. Evidence:
O07 uses a `CountDownLatch`, not `sleep`.

### Q3. Why not reserve stock at order creation?
It would make DECLINE non-destructive only with a reservation state plus expiry, adding a third
state and compensation logic. The assignment's state machine has two states; correctness is
easier to demonstrate with a single authoritative check at payment. Cost and migration path are
explicit in ADR-006. Say the cost out loud — do not pretend the choice is free.

### Q4. How does idempotency work with a different key after PAID?
The key layer handles same-key replays. The state guard handles different keys: once the order
is PAID, `PaymentStateMachine.decide` returns APPROVED with `shouldTransition=false`, so no
lock, no decrement, no version increment. This is required by the spec and is why PAID is
absorbing. A late DECLINE also resolves to APPROVED rather than rolling back.

### Q5. How would you move from mock payments to a real async provider?
Add `PAYMENT_INITIATED`/`EXPIRED` states, make the webhook idempotent by provider event id with a
unique constraint and signature verification, handle out-of-order and at-least-once delivery,
move the stock transition into the callback transaction, add reconciliation for timeouts. The
hard trade-off: money may be captured before local stock is checked, so you either reserve stock
before initiating payment or compensate with a refund. This is the price of ADR-001.

### Q6. Why a modular monolith and not microservices?
Atomic stock decrement and the PAID transition belong in one transaction; splitting them
requires a saga and eventual consistency. A monolith keeps the invariant cheap and testable.
Cost: deployment coupling and discipline to avoid cross-module writes. Maven module dependencies
are strictly downward as a structural guard.

### Q7. How do you know your tests are effective?
They assert business outcomes, not implementation details: version exactly 1, stock exactly
decremented once, byte-identical replay, one PAID row after a race. Negative tests assert zero
orders and zero success commands after failures. The E2E layer uses a real HTTP server plus a
separate DB connection. Known gaps are listed rather than hidden: no sustained-load isolation
tuning and no real-PostgreSQL run locally.

### Q8. What would you fix with more time?
A reservation state for real async payment; `event_outbox` for audit and webhook consumption; a
configurable TTL for idempotency records; contract tests generated from `openapi.yaml`; and a
load test to validate the lock strategy under contention. Order them by risk, not novelty.

### Q9. A customer says payment succeeded but the receipt is wrong. What do you look at?
Start with `X-Request-Id`: one `http_request` line gives method, path, status and latency, and the
same id is stored in `idempotency_record.request_id`. Then follow `orderId`/`idemScope`/`idemKey`
in MDC to `order_created` and `payment_approved` to verify the commit happened and see the exact
version/paidAt. A `payment_noop_after_paid` line explains a retry with a different key; a
`payment_stock_shortage` WARN explains a 409. Business errors carry the stable code without a
stack trace; only unexpected failures carry a stack. Say explicitly that credentials, headers,
query strings and bodies are not logged — debugging must not become a data leak.

## 4. Responsibility boundaries — one sentence per layer

- `app`: HTTP translation, authentication filter, correlation, exception mapping, wiring.
- `orders`: order aggregate, price snapshot, create/pay orchestration, idempotency record.
- `payment`: deterministic outcome enumeration, state-machine decision, approval transaction.
- `catalog`: menu read model and inventory operations under lock.
- `owner`: credential verification and paid-queue read model.
- `common`: money arithmetic, stable error codes, canonicalization, MDC helper — no Spring/JDBC
  dependencies (only the SLF4J API).

## 5. Rehearsal checklist

- [ ] `mvn clean verify` from a clean checkout: 123 tests, 2 skipped (Testcontainers).
- [ ] Start the packaged jar with `--spring.profiles.active=local`; health UP in under 10s.
- [ ] Run `scripts/smoke.sh`; final line `SMOKE OK`.
- [ ] Say the five-part answer for "where do you deduct stock" without looking.
- [ ] Draw the state machine and the four guards from memory.
- [ ] Explain the difference between `Idempotency-Key` and `X-Request-Id` in one sentence.
- [ ] Trace one order across `http_request` → `order_created` → `payment_approved` by request id.
- [ ] State three things that are explicitly NOT implemented, before being asked.

## 6. Honesty rules

- `NOT_RUN` means not run. Never say the PostgreSQL test passed locally; it self-skipped.
- Local persistent H2 state does not prove a real business event occurred.
- Basic auth is a local demo shortcut, not a production security control.
- Optional extensions were not traded away against the required tests.
