# Design note — Order & Checkout API slice

This note explains the decisions behind the implementation. Every decision is stated as
**context → options → choice → cost → validation**, which is also the format used in the
live discussion. Source-of-truth contracts are in `docs/phase0/`.

## 1. Scope and priorities

The assignment is deliberately narrow. The goal was not feature breadth but a slice that is
correct, persistent, API-compatible, tested and reproducible from one command.

```mermaid
flowchart LR
    C[Contract first<br/>phase0 docs] --> D[Domain<br/>pure Java]
    D --> P[Persistence<br/>explicit SQL + tx]
    P --> A[HTTP adapters<br/>6 endpoints]
    A --> V[Verification<br/>93 tests + demo smokes]
```

Each phase was committed separately with its own verification evidence
(`git log --oneline`: `b45c518` → `b27f0c3` → `a37c086` → `5b196e5` → `fe2d36a` → `b195fd1`).

## 2. Module boundaries (ADR-005)

```mermaid
graph TD
    APP[app<br/>HTTP + wiring + Flyway] --> API[api<br/>generated DTOs]
    APP --> CAT[catalog<br/>items/offers/inventory]
    APP --> ORD[orders<br/>aggregate/pricing/idempotency]
    APP --> PAY[payment<br/>state machine/mock gateway]
    APP --> OWN[owner<br/>auth/paid queue]
    ORD --> CAT
    PAY --> ORD
    PAY --> CAT
    ORD --> CMN[common<br/>Money/errors/canonicalizer]
    CAT --> CMN
    PAY --> CMN
    OWN --> CMN
```

**Why a modular monolith:** the atomic stock decrement and PAID transition share one database
transaction. Splitting into services would require a saga/outbox and turn a single commit into
eventual consistency — disproportionate for a single shop and a time-boxed assignment.

**Cost:** deployment coupling and the need for discipline to prevent cross-module table writes.
**Enforcement:** Maven module dependencies are strictly downward; only `app` depends on web
frameworks; domain modules contain no Spring/JDBC imports in main code except repository classes.

### 2.1 Contract-generated DTOs (`api` module)

**Context.** `contract/openapi.yaml` defines the wire format, but the first implementation
hand-built `JsonNode`/`ObjectNode` responses across five controllers. Contract constraints
(`quantity: 1..20`, required fields, response codes) were duplicated as literals in service
code: two independent sources of truth with no compile-time drift signal. This is the wire
equivalent of the startup-config problem addressed in section 7.

**Options.** (A) add a contract-consistency test and keep hand-written responses;
(B) run the full Spring generator, including controller interfaces and `@RequestBody DTO`
signatures; (C) generate models only and map them explicitly in the web layer.

**Choice.** (C). A dedicated `api` Maven module runs `openapi-generator-maven-plugin` at
`generate-sources` and emits models into `api/target/generated-sources` (gitignored) — no API
interfaces, no supporting files. The `api` module holds generated models only, so domain
modules keep their logic framework-free. The wire mapping is done by `ApiMapper`, a MapStruct interface whose
implementation is generated at compile time from typed domain objects.

Generated models use `modelNamePrefix=Api` (`ApiOrder`, `ApiMenuItem`, ...), so DTOs and
domain records with the same business name can both be imported by short name in the web
layer. Renaming the domain types to `OrderEntity`/`MenuItemEntity` was rejected: these are
immutable records mapped by `JdbcTemplate`, not JPA entities, and `PricedLine` is a value
object — an `Entity` suffix would assert a persistence layer that does not exist. The
`ApiError` schema is mapped explicitly so the prefix does not become `ApiApiError`.

The supplied contract is used verbatim: `contract/openapi.yaml` is identical to
`docs/reqs/openapi-draft.yaml`, so the wire format matches `docs/reqs/reference_fixtures.json` exactly.
The domain's internal `PricedLine.nameSnapshot` is mapped to the contract's `OrderLine.name`
via an explicit `@Mapping`; the optimistic-lock version stays internal and is not exposed as
a wire field. `format: date-time` maps to `java.time.Instant`, not `OffsetDateTime`, so
serialisation stays byte-identical to the old `Instant.toString()` output
(`write-dates-as-timestamps: false`).

```mermaid
flowchart LR
    B[request body] --> C["@Valid @RequestBody<br/>strict binding + Bean Validation"]
    C --> P[DTO → JsonNode projection]
    C --> D[domain parse<br/>typed draft]
    P --> H[payloadCanonicalizer.hash<br/>semantic SHA-256]
    H --> I[(idempotency_record<br/>response snapshot)]
    D --> M[ApiMapper<br/>MapStruct compile-time] --> R[wire JSON]
    I -. replay: readValue .-> M
```

The validated DTO **is** the canonical payload. Binding already drops undeclared fields and
rejects non-integer quantities, and `@NotNull`/`@Size` guarantee that neither `null` nor a
missing field can reach the hash — so hashing the DTO projection compares exactly the declared
field values and nothing else. The canonicalizer keeps the three rules a DTO cannot express:
NFC-normalized strings and keys, sorted object keys, and cart lines sorted by
`(itemId, quantity)`. On replay, the stored JSON snapshot is deserialised back into the typed
aggregate and fed through the *same* `ApiMapper`, so first call and replay produce
byte-identical JSON by construction rather than by a second hand-written code path.

Hashing the projection is not a semantic change: for every contract-compliant body the digest
is identical to the earlier raw-tree implementation (`PayloadCanonicalizerTest` pins all three
contract payloads), which is what lets existing idempotency records stay valid.

**Why MapStruct rather than hand-written mapping.** An earlier iteration mapped from
`JsonNode` with a hand-written `ApiDtoMapper`; that is ~150 lines of `node.get(...).asText()`
boilerplate with no compile-time drift detection, and it duplicates the field names already
declared in the contract. MapStruct generates the field copying from typed records/objects,
so adding a schema field without a matching source breaks the build. It is deliberately
scoped to the *response* direction: request bodies are bound to generated DTOs and validated
with `@Valid`, and their projection is the hash input; error responses stay a stable `Map`
(section 8).

**Cost.** One extra module, two build plugins (generator + MapStruct annotation processor),
generated code that must not be hand-edited, and DTO carriers (`MenuView`, `PaidOrdersView`)
for the two endpoints whose wire shape wraps several domain records. A typed `@RequestBody`
signature needs no raw-byte cache: the hash reads the validated DTO, so we still generate
models only and no generated controller interface constrains the method shape.

**Request-side constraints.** With `useBeanValidation=true` the same generator emits
`@NotNull`, `@Size`, `@Min`, `@Max` and cascading `@Valid` from the schema, so required fields,
`customerName: 1..80`, non-empty `items` and `quantity: 1..20` have one source of truth in
the contract instead of duplicated service literals. `OrderController#create` takes
`@Valid @RequestBody ApiCreateOrderRequest` on a `@Validated` controller, so Spring MVC
validates the body before the handler runs and `MethodArgumentNotValidException` maps to the
same `VALIDATION_ERROR` (400) envelope. Because validation happens at the edge, a rejected
request never reaches the idempotency store: the caller can retry the same key with a
corrected body. `PaymentController#pay` uses the same shape with `ApiMockPaymentRequest`.

The service keeps an explicit `Validator.validate(...)` on its byte-array entry points, which
bypass the web layer: same generated annotations, same envelope, one rule set with two entry
points rather than two sources of truth. Only all-whitespace strings need an explicit semantic
check because `minLength: 1` cannot express "not blank".

**Where each rule is enforced.** Validation sees the bound value, not the wire literal, so the
`type: integer` declaration cannot rely on `@Min`/`@Max` alone. `JacksonStrictnessConfig` sets
`CoercionAction.Fail` for float, string and boolean input to integer targets: `2.5`, `1.0`,
`"2"` and `true` now fail while binding, before validation and before the hash. Three layers,
three jobs — binding enforces the declared JSON type, Bean Validation enforces presence and
range, and the canonicalizer enforces semantic equality.

There is no separate hash whitelist: the DTO's declared fields *are* the whitelist, because
undeclared fields never survive binding. This replaces the earlier `CanonicalizationSchema`
plus its warning log; docs/phase0/05 step 5 (undeclared fields excluded) still holds, only the
mechanism moved from an explicit path list to the generated model.
The `api` module is therefore a compile dependency of `orders` and `payment` as well as `app`;
it contains only generated models, no web adapter.

**Validation.** `mvn verify`: 93 tests, 0 failures, 0 errors, 1 Docker-only skip.
`ContractDtoCompatibilityTest` locks both aliases, `Instant.toString()` formatting on
create/pay/receipt/owner responses and byte-identical idempotency replay; live HTTP checks
confirmed byte-identical create and pay replays. Both demo clients were re-run unchanged:
customer-demo 27/27 checks, owner-demo 42/42 (including the two real upstream proxies).

## 3. Payment state machine (ADR-001, ADR-003)

```mermaid
stateDiagram-v2
    [*] --> PENDING_PAYMENT: create (201)
    PENDING_PAYMENT --> PAID: APPROVE [stock ok] / atomic tx
    PENDING_PAYMENT --> PENDING_PAYMENT: DECLINE / no side effect
    PAID --> PAID: any key, any outcome / no-op replay
    PAID --> [*]
```

**PAID is absorbing.** A late DECLINE returns `APPROVED` and does not regress the order.
This is verified by `PaymentStateMachineTest` and by expected result O06.

**Where stock is deducted:** only inside the APPROVE transaction. Creation performs an
*advisory* check for fast failure but writes no inventory. This keeps DECLINE non-destructive
(spec rule 4) without introducing a reservation state. Cost: in a real asynchronous provider
there is a window where money is captured but local stock is insufficient; the migration path
to reservation or reconciliation is recorded in ADR-006.

## 4. Atomic approval (ADR-002)

The APPROVE transaction executes in this fixed order:

```mermaid
sequenceDiagram
    participant C as Client
    participant P as PaymentService
    participant O as orders table
    participant I as menu_item table
    participant E as idempotency_record
    C->>P: POST /payments/mock (APPROVE)
    P->>E: PAY key replay check (outside tx)
    P->>O: SELECT ... FOR UPDATE (order)
    P->>I: SELECT ... FOR UPDATE (items, sorted id)
    P->>I: UPDATE ... WHERE stock >= qty
    P->>O: UPDATE status=PAID, paid_at, version+1 WHERE version=expected
    P->>E: INSERT success command (same tx)
    P-->>C: 200 APPROVED
```

Guards, in order of strength:
1. State machine decision (pure function).
2. Row locks on order and inventory (fixed order prevents deadlock).
3. Conditional `UPDATE ... WHERE stock >= qty` with affected-row check.
4. `CHECK (available_stock >= 0)` in the database as the last line of defence.

Isolation: `READ_COMMITTED` plus row locks is sufficient because all writes go through the
locked path. `SERIALIZABLE` would be simpler to reason about but unnecessarily expensive for a
single shop. Verified on H2 and prepared for PostgreSQL via Testcontainers.

## 5. Idempotency (ADR-003)

Two namespaces, two layers:

| Layer | Mechanism | Protects against |
|---|---|---|
| Key replay | `UNIQUE(scope, key)` + SHA-256 of canonical payload | identical retries and key reuse with different bodies |
| State guard | `status == PAID → no-op` | retries with a **different** key after PAID |

`scope` is `CREATE` or `PAY`, so a client can reuse one business tracking id across the two
operations without false conflicts. The payload hash is semantic, not byte-level: object keys
are sorted, strings NFC-normalized, cart lines sorted by `(itemId, quantity)`, non-integral
numbers are rejected, and fields outside the endpoint's declared schema are discarded with a
warning. This is why O03 replays correctly even with a differently ordered body, and why a
retry that adds or changes an undeclared `clientTrace` field still replays instead of 409.

The original response JSON is stored with the record and returned verbatim, so `id`,
`orderNumber` and `createdAt` never drift between the first call and a replay.

**Cost:** an extra system table and a canonicalization algorithm that must be tested. TTL is
intentionally absent for the assignment (UNKNOWN U-01); a production service would bind it to
the client retry window.

## 6. Price snapshot (ADR-004)

`order_line` stores `name_snapshot` and `unit_price_minor`; the order stores currency and the
three totals. Reads never join live catalogue prices. Expected result O01 changes the catalogue price
after creation and confirms the old order still returns 1150. This is a feature (auditability),
not a bug — documented as such in the API guide.

Pricing is a pure function: `subtotal = Σ(unit × qty)`, `discount = Σ min(qtyA,qtyB) ×
(priceA + priceB − bundle)`, `total = subtotal − discount`, all in `long` minor units with
`Math.*Exact` overflow detection. Overlapping offers are rejected explicitly (phase0 U-04)
rather than double-discounting a unit.

## 7. Fail-fast startup and observability

A demo that cannot start is not a working demo, so a missing or malformed
configuration value must fail at boot with a precise message rather than at the first request.
Two mechanisms address this:

1. `AppStartupProperties` validates currency, owner username and PBKDF2 verifier shape at
   context startup with precise messages.
2. `StartupGuard` verifies seed counts, owner verifier format and its equality with the
   seeded `owner_account` row, absence of plaintext passwords and sequence baseline,
   aborting startup on any mismatch.

The Basic-auth filter verifies against the configured verifier, never against the database
row. The equality check makes the configuration the single source of truth: an environment
override that leaves the seed describing a different credential fails the boot instead of
silently drifting.

`X-Request-Id` (or a generated UUID) is written to MDC, echoed in the response header, and
stored in `idempotency_record.request_id`. It is deliberately distinct from the business `Idempotency-Key`: the correlation id changes
per request while the idempotency key survives retries.
No credentials or payment secrets are logged.

### 7.1 Logging design

Logging was added as a cross-cutting concern after the first implementation pass: the code had
correct behaviour but almost no post-hoc debuggability. The chosen shape is deliberately cheap
to grep and safe to ship:

```mermaid
flowchart LR
    R[CorrelationIdFilter<br/>validate + MDC requestId] --> L[RequestLoggingFilter<br/>one http_request line]
    L --> S[Service layer<br/>orderId / idemScope / idemKey in MDC]
    S --> E[ApiExceptionHandler<br/>code + status, stack only for 500]
    L & S & E --> O[logback-spring.xml<br/>console + rolling file]
```

| Event | Level | Why it exists |
|---|---|---|
| `http_request` | INFO / WARN / ERROR | single completion record with status and latency |
| `order_created`, `payment_approved`, `payment_declined` | INFO | business milestones, emitted after commit |
| `payment_noop_after_paid`, `*_idempotency_replay` | INFO | proves absorbing state and replay paths in logs |
| `api_rejected`, `api_validation_failed` | WARN / INFO | expected failures without noisy stack traces |
| `api_unexpected_error`, `http_request_exception` | ERROR | unexpected failures with stack traces |
| `owner_auth_failed` | WARN | coarse reason only; never username or password |

`MdcContext` is a try-with-resources scope that restores previous MDC values, so a service adding
`orderId` cannot leak it into the next request. Values are sanitised against CRLF/control-character
injection before reaching an appender. `logback-spring.xml` uses one pattern for console and a
10 MB × 14-day rolling file; `COFFEE_LOG_DIR` relocates the file in containers.

**Cost:** a small amount of boilerplate in two filters plus one helper in `common`.
**Alternative rejected:** per-repository SQL logging — too noisy and it would duplicate the request
summary without adding business meaning.

## 8. Error mapping

Business failures never become 500: validation → 400, semantic item errors → 422, not found →
404, state/stock/key conflicts → 409, owner auth → 401 with `WWW-Authenticate`. Codes are stable
strings registered in `docs/phase0/01-contract-matrix.md`, implemented as
`common.error.ApiErrorCode`, and asserted in the API tests.

The catch-all handler is the last line of defence, not a blanket 500: rejections Spring raises
before a handler runs (unsupported media type 415, unsupported method 405, unmapped path 404)
implement `ErrorResponse`, so the handler keeps their status and logs them at INFO. Only a
genuine fault reaches 500 `INTERNAL_ERROR` with a stack trace — otherwise a client sending
`text/plain` would page an on-call engineer with a false "unexpected error".

## 9. Test strategy

| Layer | What it proves | Example |
|---|---|---|
| Pure unit | business rules without infrastructure | `PricingEngineTest`, `PaymentStateMachineTest` |
| Canonicalization | semantic idempotency equality | `PayloadCanonicalizerTest` |
| Contract DTO | generated DTO wire compatibility, replay bytes | `ContractDtoCompatibilityTest` |
| Service + DB | transaction, rollback, version, stock | `Phase3PersistenceTest` |
| HTTP (MockMvc) | status codes, error shapes, auth | `Phase4ApiTest` |
| Real HTTP + DB | end-to-end expected results O01–O11 | `Phase5ExpectedResultsE2ETest` |
| Real PostgreSQL | production dialect path | `PostgresIntegrationTest` (skipped without Docker) |

Race tests use `CountDownLatch`, never `Thread.sleep`, so they are deterministic.

## 10. Known limitations

- Basic auth is demo-only; TLS is required in any real deployment.
- No real payment gateway, webhook, refund, tax, BOM, multi-store or UI (explicit scope exclusions).
- PostgreSQL runtime path: the Testcontainers test self-skips on this host because Docker's
  `wsl.exe` is blocked, but the packaged jar was also run against a real PostgreSQL 15.20
  container, which is how two dialect defects (`CLOB`, `varchar = uuid`) were found; the H2
  PostgreSQL-compatibility profile remains the fast fallback for the suite.
- Isolation tuning under sustained load and multi-instance clock skew are not tested.
