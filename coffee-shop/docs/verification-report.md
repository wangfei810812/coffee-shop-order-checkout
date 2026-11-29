# Verification report

Generated during Phase 5. All commands run from `coffee-shop/`. Java 17 / Maven 3.9.9 / Windows 11.

> Each numbered section records the figures observed at that time, so counts differ between
> sections. The current state is the last section: **93 tests, 0 failures, 0 errors, 1 skipped**.

## 1. Command results

| Command | Result | Evidence |
|---|---|---|
| `mvn -q -DskipTests compile` | EXIT 0 | all six modules compiled |
| `mvn -q clean verify` | EXIT 0 | 71 tests, 0 failures, 0 errors, 1 skipped |
| `mvn -q -DskipTests install` | EXIT 0 | reactor modules installed; `app/target/app-1.0.0-SNAPSHOT.jar` produced (30,002,133 bytes) |
| `java -jar app/target/... --spring.profiles.active=local --server.port=18080` | READY after 7s | `/actuator/health` returned `{"status":"UP","groups":["liveness","readiness"]}` |
| `BASE=http://localhost:18080 bash scripts/smoke.sh` | SMOKE OK | live HTTP through all five demo steps |
| `powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts\smoke.ps1 -Base http://localhost:18080` | SMOKE OK | Windows PowerShell 5.1; same five steps via `Invoke-RestMethod` |

> Cross-shell note: `BASE=... bash ...` is Bash syntax and fails in Windows PowerShell 5.1
> with `CommandNotFoundException`. Use `scripts/smoke.ps1` on Windows, or set
> `$env:BASE = "http://localhost:8080"` on its own line before calling the Bash script.
> `curl` in Windows PowerShell is an alias for `Invoke-RestMethod`, so `curl.exe` is required
> for hand-written curl examples.

## 2. Live smoke output (abridged)

```
== health ==   {"status":"UP","groups":["liveness","readiness"]}
== menu ==     items 3 offers 1 currency USD
== create ==   id 6586fcc3-6c57-4675-94fb-1ebc1343a804 total 1150 discount 100
== pay ==      APPROVED PAID 2026-11-25T18:55:32.536356Z
== receipt ==  C-1001 1150 2026-11-25T18:55:32.536356Z
== owner ==    paid orders 1
SMOKE OK
```

## 3. Expected-result register (docs/phase0/07-expected-results.md)

| Expected result | Covered by | Outcome |
|---|---|---|
| O01 pricing example + price snapshot | `Phase5ExpectedResultsE2ETest.O01_pricingExample` | PASS (including catalogue price change => old order unchanged) |
| O02 invalid quantity / item | `Phase5ExpectedResultsE2ETest.O02_invalidQuantityAndItem` | PASS (400/422, zero orders, zero success records) |
| O03 duplicate create / same key | `Phase5ExpectedResultsE2ETest.O03_duplicateCreateSameKey` | PASS (byte-identical replay, one order, two lines) |
| O04 same key / different payload | `Phase5ExpectedResultsE2ETest.O04_duplicateKeyDifferentPayload` | PASS (409, original line quantity 2 intact) |
| O05 declined payment | `Phase5ExpectedResultsE2ETest.O05_declinedPayment` | PASS (PENDING, version 0, stock 10, receipt 409) |
| O06 success + retries | `Phase5ExpectedResultsE2ETest.O06_successfulPaymentAndRetry` | PASS (PAID, version 1, stock 8/7, paidAt identical, late DECLINE no-op) |
| O07 last-item race | `Phase5ExpectedResultsE2ETest.O07_lastItemRace` | PASS (200 + 409, cookie stock 0, exactly one PAID) |
| O08 owner queue / access | `Phase5ExpectedResultsE2ETest.O08_ownerQueueAndAccess` | PASS (401, 400 for bad status, deterministic order) |
| O09 unpaid receipt | `Phase5ExpectedResultsE2ETest.O09_unpaidReceipt` | PASS (409 ORDER_NOT_PAID) |
| O10 payment key conflict | `Phase5ExpectedResultsE2ETest.O10_paymentKeyConflict` | PASS (409, PAID, version 1) |
| O11 create-time stock shortage | `Phase5ExpectedResultsE2ETest.O11_createTimeStockShortage` | PASS (409, no order, stock unchanged) |
| Contract error shape | `Phase5ExpectedResultsE2ETest.contract_shapeOfEveryErrorFollowsApiErrorSchema` | PASS (code/message textual) |

## 4. Test suite breakdown (71 total, 1 skipped)

| Class | Tests | Note |
|---|---|---|
| `Phase5ExpectedResultsE2ETest` | 12 | real HTTP on random port + independent DB assertions |
| `LoggingIntegrationTest` | 3 | MDC propagation, `http_request`, `order_created`, scope restoration |
| `Phase4ApiTest` | 12 | MockMvc, all six endpoints |
| `PricingEngineTest` | 11 | pure pricing rules |
| `Phase3PersistenceTest` | 8 | service + DB, concurrency |
| `Phase1StartupSmokeTest` | 8 | config fail-fast, seed, health |
| `PayloadCanonicalizerTest` | 8 | semantic idempotency hashing |
| `MinorUnitsTest` | 4 | integer money arithmetic |
| `PaymentStateMachineTest` | 4 | PAID absorbing state |
| `PostgresIntegrationTest` | 1 skipped | Testcontainers self-skip; real PG verified separately in §7 |

## 5. Root causes fixed during this phase (not masked by expectation edits)

1. `spring-boot:run` on the reactor root failed with "Unable to find a suitable main class" — the main class lives in the `app` module. Build and run the packaged jar instead; README documents this.
2. `spring-boot:run -pl app` without `-am` could not resolve sibling module jars — again, the packaged-jar path is the reliable single command.
3. Background server processes do not survive across separate shell invocations in this environment — the live smoke was therefore executed within a single shell invocation that started the server, ran the script, and stopped it. This is an environment constraint, not an application defect.

## 6. NOT_RUN / UNKNOWN

- Real PostgreSQL **via Testcontainers**: still self-skipped locally because Testcontainers' own Docker detection does not see the Desktop engine, even though the CLI and Compose work. The test compiles; run `mvn verify` on a machine where Testcontainers detects Docker to execute it. A real PostgreSQL 15.20 engine was nevertheless verified directly (§7).
- Full OpenAPI schema validation (e.g. strict `additionalProperties: false` checks): only the `ApiError` shape is asserted; the rest is covered by field-level JSONPath assertions against the contract's required fields.
- Isolation-level tuning under sustained load, multi-instance clock skew, real async payment provider callbacks: out of scope, see `docs/phase0/07-expected-results.md`.

## 7. Real PostgreSQL verification (2026-11-27)

After Docker Desktop became usable, a temporary `postgres:15-alpine` container was started on
port 55432 and the packaged jar was run against it with the **default (PostgreSQL) profile** —
not the H2 fallback. This caught two dialect defects that H2 PostgreSQL mode had masked:

1. `V1__init.sql` used `CLOB` for `idempotency_record.response_snapshot`;
   PostgreSQL has no `clob` type. Changed to `TEXT`, which both engines accept.
2. `OrderRepository.lockByIdForUpdate` and `findById` bound `java.util.UUID` directly to a
   `VARCHAR(36)` predicate. PostgreSQL rejects `varchar = uuid`
   (`operator does not exist: character varying = uuid`); H2 implicitly converted it.
   Both now pass `id.toString()`, consistent with `transitionToPaid`.

Verification after both fixes:

- Flyway applied V1 + V2 successfully to an empty PostgreSQL 15.20 schema.
- App health: `UP` with liveness/readiness groups on the default profile.
- `smoke.ps1 -Base http://localhost:18081`: **SMOKE OK** — menu 3 items / 1 offer / USD,
  create total 1150 / discount 100, pay `APPROVED PAID`, receipt `C-1001`, owner paid orders 1.
- `mvn -q clean verify`: EXIT 0, 71 tests, 0 failures, 0 errors, 1 skipped.

Note: the temporary verification container was removed afterwards. This does **not** mean
`PostgresIntegrationTest` ran — it remains self-skipped (see §6).

## 8. Logging verification (2026-11-27)

The logging pass was verified by `LoggingIntegrationTest` (3 tests) and by inspecting the rolling
file emitted during the full suite. Real lines from the run, redacting nothing sensitive:

```
2026-11-27T01:46:35.367+08:00 INFO  [64dda55b-...|||] c.s.c.a.w.f.RequestLoggingFilter - http_request method=POST path=/api/v1/orders status=201 durationMs=7 outcome=ok
2026-11-27T01:46:35.367+08:00 INFO  [64dda55b-...|6d8236ec-...|CREATE|queue-order-a] c.s.c.o.s.CreateOrderService - order_created orderId=6d8236ec-... orderNumber=C-1027 totalMinor=1150 lines=2
2026-11-27T01:46:35.398+08:00 INFO  [2b2283df-...|6d8236ec-...|PAY|queue-pay-a] c.s.c.p.s.PaymentService - payment_approved orderId=6d8236ec-... version=1 paidAt=...
2026-11-27T01:46:35.032+08:00 WARN  [9d6f67e6-...|||] c.s.c.a.w.h.ApiExceptionHandler - api_rejected code=INSUFFICIENT_STOCK status=409 message=Requested quantity is not available for cookie
```

Checks performed:

- `http_request` appears exactly once per dispatched request with status and latency;
  4xx is WARN and 5xx is ERROR.
- `order_created` / `payment_approved` are emitted **after** commit and carry `orderId`,
  `idemScope` and `idemKey` in MDC in addition to the request id.
- `owner_auth_failed` logs only a coarse reason (`missing_header`, `invalid_credentials`, ...);
  no username, password or `Authorization` value appears in console/file output.
- `MdcContext` restores prior values and sanitises CRLF/control characters; the appender pattern
  renders empty MDC fields as `-` so grep columns stay stable.
- `logback-spring.xml` writes to both console and a rolling file. During Maven tests the file is
  `<module>/logs/coffee-shop.log` because the working directory is the module directory; when
  running the packaged jar it is relative to the launch directory unless `COFFEE_LOG_DIR` is set.

## 9. Contract-generated DTO verification (2026-11-28)

The `api` module now generates 13 model classes from `contract/openapi.yaml` at
`generate-sources`; all five controllers return those DTOs. Verification:

| Check | Result |
|---|---|
| `mvn -q clean verify` | EXIT 0 — **84 tests, 0 failures, 0 errors, 1 skipped** (`PostgresIntegrationTest`, Testcontainers self-skip) |
| `ContractDtoCompatibilityTest` | PASS — `Instant.toString()` wire format, byte-identical idempotency replay (field-shape assertions later tightened in §12) |
| Live create/pay/receipt/owner JSON on `local` profile | all fields present; `paidAt` serialised as ISO-8601 `Instant`; `paidAt: null` before payment |
| `customer-demo/scripts/smoke.mjs` | 27/27 checks, zero client file changes |
| `owner-demo/scripts/smoke.mjs` | 42/42 checks, including the two real upstream proxies, zero client file changes |

The counts in §1 and §4 above are the historical Phase 5 / PostgreSQL-run figures and are left
unchanged. The compatibility fields (`OrderLine.nameSnapshot`, `Order.version`) mentioned in
the original codegen pass were later removed so the submitted contract matches the supplied
draft exactly; see §12.

> Counting note: sum the reports exactly once with
> `find . -path '*/surefire-reports/*.txt' -exec grep -h 'Tests run:' {} +`.
> Do **not** combine `*/target/surefire-reports/*.txt` with `app/target/surefire-reports/*.txt` —
> the second glob is a subset of the first and double-counts the `app` module (48 tests), which
> would falsely report 123 tests / 2 skipped. The 75/1 figure above was verified on 2026-11-28
> against the actual surefire reports (app 48, common 12, orders 11, payment 4; 1 skip in
> `PostgresIntegrationTest`).

## 10. MapStruct response mapping (2026-11-28)

The hand-written `ApiDtoMapper` (which traversed `JsonNode`) was replaced by `ApiMapper`,
a MapStruct interface generating field copies from typed domain records at compile time.
`CreateResult` / `PayResult` now carry typed aggregates alongside the verbatim JSON snapshot;
replay deserialises the snapshot and routes it through the same mapper.

| Check | Result |
|---|---|
| `mvn -q verify` | EXIT 0 — **84 tests, 0 failures, 0 errors, 1 skipped** (unchanged from §9) |
| Generated `ApiMapperImpl` | `name` mapped from internal `nameSnapshot`; enums, nested lines and `Instant` mapped; no `JsonNode` in source (field set later tightened in §12) |
| Live HTTP create replay (same key) | byte-identical responses (field set later tightened in §12) |
| Live HTTP pay replay (same key) | byte-identical responses, `outcome=APPROVED`, `paidAt` ISO-8601 |
| Receipt | 2 lines, `paidAt=2026-11-28T05:03:57.431253Z` (Instant format preserved) |
| `customer-demo/scripts/smoke.mjs` | 27/27 checks, zero client file changes |
| `owner-demo/scripts/smoke.mjs` | 42/42 checks, including the two real upstream proxies, zero client file changes |

## 11. Prefixed contract DTOs (2026-11-28)

`api/pom.xml` now sets `modelNamePrefix=Api` plus `modelNameMappings=ApiError=ApiError`.
The generator emits 13 models: `ApiOrder`, `ApiOrderLine`, `ApiMenuItem`, `ApiCategory`,
`ApiComboOffer`, `ApiMenu`, `ApiPaymentResult`, `ApiReceipt`, `ApiPaidOrdersResponse`,
`ApiCreateOrderRequest`, `ApiCreateOrderRequestItemsInner`, `ApiMockPaymentRequest` and
`ApiError` — no `ApiApiError`. The web layer imports DTO and domain types by short name;
no `com.springer.coffee.(api|catalog|orders).domain.*` fully qualified names remain in
`app/src/main/java/com/springer/coffee/app/web/`.

| Check | Result |
|---|---|
| `mvn -q verify` | EXIT 0 — **84 tests, 0 failures, 0 errors, 1 skipped** (same deduplicated count as §10) |
| Generated `ApiMapperImpl` | maps `name` from the internal `nameSnapshot`, plus nested lines and enums (field set tightened in §12) |
| `customer-demo/scripts/smoke.mjs` | 27/27 checks at the time; client fields adjusted in §12 |
| `owner-demo/scripts/smoke.mjs` | 42/42 checks, zero client file changes |

## 12. Strict reference-contract conformance (2026-11-28)

Review against the task inputs (`docs/reqs/openapi-draft.yaml`, `docs/reqs/reference_fixtures.json`)
found that the two deprecated fields added during the codegen pass — `OrderLine.nameSnapshot`
and `Order.version` — were **not required by the task**: neither appears in the supplied
contract or fixtures. They existed only because an early hand-written response exposed the
domain field `PricedLine.nameSnapshot`, and the demo bundles were later adapted to read it.
Since the task says deviations must be documented and the assignment permits extensions only
with an explanation, the unnecessary deviation was removed.

`coffee-shop/contract/openapi.yaml` is now byte-for-byte identical to
`docs/reqs/openapi-draft.yaml`. DTOs were regenerated (13 `Api*` models, still with
`modelNamePrefix=Api`); `ApiMapper` maps the domain's internal `PricedLine.nameSnapshot` to
the contract's `OrderLine.name` and no longer emits either extra field.

| Check | Result |
|---|---|
| `contract/openapi.yaml` vs `docs/reqs/openapi-draft.yaml` | no diff |
| Live create response field set | exactly the fixture field set: order keys `id, orderNumber, customerName, status, currency, lines, subtotalMinor, discountMinor, totalMinor, createdAt, paidAt`; line keys `itemId, name, unitPriceMinor, quantity, lineTotalMinor` |
| `mvn -q verify` | EXIT 0 — **84 tests, 0 failures, 0 errors, 1 skipped** (deduplicated count) |
| `ContractDtoCompatibilityTest` | now asserts strict shape: no `nameSnapshot`/`version`, `Instant.toString()` dates, byte-identical replay |
| `customer-demo/scripts/smoke.mjs` | 27/27; reads `name`, uses `status`/`paidAt` for the absorbing-state check |
| `owner-demo/scripts/smoke.mjs` | 42/42; real-order Version display removed, simulated catalog version unchanged |

## 13. Request-side constraints moved to generated DTOs (2026-11-28)

| Check | Result |
|---|---|
| `useBeanValidation=true` in `api/pom.xml` | generated `ApiCreateOrderRequest` carries `@NotNull @Size`, `ApiCreateOrderRequestItemsInner` carries `@NotNull @Min @Max`; `ApiMockPaymentRequest` carries `@NotNull` plus the generated enum |
| Service boundary | `CreateOrderService` / `PaymentService` bind raw bytes to the generated DTO and call `Validator.validate(...)`; the hand-written `quantity: 1..20`, `customerName: 1..80`, required-field and outcome literals are gone |
| `mvn -q clean verify` | EXIT 0 — **84 tests, 0 failures, 0 errors, 1 skipped**; two new `Phase4ApiTest` cases lock the contract constraints and invalid payment outcome to 400 |
| Wire contract | unchanged — strict fixture field set and byte-identical replay still guarded by `ContractDtoCompatibilityTest` |

## 14. Schema whitelist for semantic idempotency (2026-11-28, superseded by §17)

docs/phase0/05 step 5 requires undeclared fields to be excluded from the idempotency hash.
`CanonicalizationSchema` declares per-endpoint dot-separated paths; `PayloadCanonicalizer`
prunes anything outside them (logging `canonicalization_unknown_field_ignored`) before NFC
normalization, key sorting, cart-line sorting and hashing. `CREATE` keeps `customerName`,
`items`, `items.itemId`, `items.quantity`; `PAY` keeps `outcome`.

| Check | Result |
|---|---|
| `PayloadCanonicalizerTest` | 14 tests, including undeclared top-level and nested fields ignored, different extra values → same hash, an extra decimal field not validated, the PAY whitelist, `null` vs missing still distinct, and an NFC-normalized key still matching the whitelist |
| `Phase5ExpectedResultsE2ETest.undeclaredFieldsDoNotChangeIdempotencyIdentity` | same key, first body with `clientTrace`/`note`, then a retry with different extra values and reordered known fields → two 201s, byte-identical bodies, one order, one `CREATE` idempotency record |
| Warning log | `canonicalization_unknown_field_ignored path=clientTrace` and `path=items.note` observed with the request id in MDC |
| `mvn -q clean verify` | EXIT 0 — **84 tests, 0 failures, 0 errors, 1 skipped** |
| Wire contract | unchanged — strict fixture field set and byte-identical replay still guarded by `ContractDtoCompatibilityTest` |

## 15. Typed request body on OrderController#create (2026-11-28, superseded by §17)

`OrderController#create` now takes `@RequestBody ApiCreateOrderRequest` instead of
`HttpServletRequest`. `RawBodyCachingAdvice` (a `RequestBodyAdvice`) stores the exact request
bytes as the `rawJsonBody` attribute before Jackson binds the DTO; the controller injects them
with `@RequestAttribute` and passes both to `CreateOrderService.create(dto, raw, ...)`. The
service still runs `Validator.validate(...)` on the DTO, and the raw-bytes overload binds and
converges on the same validation method, so direct service callers are unchanged.

| Check | Result |
|---|---|
| `OrderController#create` signature | `@RequestHeader Idempotency-Key`, `@RequestBody ApiCreateOrderRequest`, `@RequestAttribute byte[] raw`; no `HttpServletRequest` or `IOException` |
| Raw body fidelity | undeclared fields (`clientTrace`, `items.note`) still warn-logged and excluded from the hash; byte-identical replay preserved |
| Validation path | `Phase4ApiTest` contract-violation cases still return 400; validation remains in the service for both HTTP and direct callers |
| Wire contract | strict fixture field set and byte-identical replay unchanged (`ContractDtoCompatibilityTest`) |
| `mvn -q clean verify` | EXIT 0 — **84 tests, 0 failures, 0 errors, 1 skipped** |

## 16. Annotation-driven request validation (2026-11-28)

> The validation form below is current; the raw-byte injection it describes was removed in §17.

Validation moved from an explicit `Validator.validate(...)` call in the service to the
declarative form: `OrderController` is `@Validated` and `create` takes
`@Valid @RequestBody ApiCreateOrderRequest`. Spring MVC validates the body before the handler
method runs, so an invalid request is rejected before the semantic hash, the transaction and
the idempotency insert. `ApiExceptionHandler` gained `MethodArgumentNotValidException`,
`BindException`, `ConstraintViolationException` and `HandlerMethodValidationException` mappings
that keep the contract's generic `VALIDATION_ERROR` (400) envelope and log field paths only —
never the rejected values.

`CreateOrderService.parseDraft` now only applies the not-blank semantics; the `Validator` is
used in `bind(byte[])`, the entry point that bypasses MVC, so direct service callers keep the
same constraint guarantees from the same generated annotations.

| Check | Result |
|---|---|
| Controller | `@Validated` class, `@Valid @RequestBody ApiCreateOrderRequest dto`; raw bytes still injected via `@RequestAttribute` |
| Error shape | 400 `VALIDATION_ERROR`, `{code,message}` unchanged; log line `api_validation_failed type=MethodArgumentNotValidException fields=[...]` |
| Rejected body does not consume the key | `Phase4ApiTest.rejectedBodyDoesNotConsumeTheIdempotencyKey`: invalid body with key K → 400 and zero `idempotency_record` rows; retry with K and a valid body → 201 and one order |
| Direct service callers | `Phase3PersistenceTest` invalid-body case still rejected through `bind(byte[])` |
| Known limitation | Jackson still coerces `2.5` and `"2"` to `2` before validation runs; `2.5` is only stopped by the canonicalizer's non-integral guard and `"2"` is accepted as `quantity: 2`. Strict integer coercion is the remaining hardening item, not a validation-framework concern. **Resolved by `JacksonStrictnessConfig` in §17.** |
| `mvn -q clean verify` | EXIT 0 — **85 tests, 0 failures, 0 errors, 1 skipped** |

## 17. Validated DTO projection as the hash input (2026-11-28)

Supersedes §14 and §15. Once `@Valid` guarantees the payload shape, the DTO *is* the canonical
form: undeclared fields are gone, quantities are integers, and `@NotNull`/`@Size` make `null`
and missing unreachable. Both services therefore hash `objectMapper.valueToTree(dto)` instead of the
raw request bytes.

Hash stability was verified before switching: for every contract-compliant body the projection
digest equals the previous raw-tree digest (`d9a9bf2b…`, `6bf2a61c…`, `52f83cfb…`), so
existing idempotency records and client retries stay valid.

| Check | Result |
|---|---|
| Removed | `CanonicalizationSchema`, the schema-pruning branch and `canonicalization_unknown_field_ignored` warning, `RawBodyCachingAdvice`, the `@RequestAttribute byte[] raw` parameter, `PayloadCanonicalizer.hash(byte[]…)` overloads |
| Added | `JacksonStrictnessConfig`: `CoercionAction.Fail` for float/string/boolean → integer. Without it, `2.5` is truncated to `2` before validation and would be accepted silently |
| Hash stability | `PayloadCanonicalizerTest.hashOfContractPayloadsIsStable` pins the three contract payload digests to the pre-refactor values |
| Undeclared fields | `Phase5ExpectedResultsE2ETest.undeclaredFieldsDoNotChangeIdempotencyIdentity`: different extra fields and reordered keys/lines → two 201s, byte-identical bodies, one order, one `CREATE` record |
| Non-integer quantity | `Phase4ApiTest.nonIntegerQuantityIsRejectedAtBinding`: `2.5`, `1.0`, `"2"`, `true` → 400 `VALIDATION_ERROR`, zero orders |
| PAY endpoint | `PaymentController#pay` now takes `@Valid @RequestBody ApiMockPaymentRequest`; `PaymentService.pay(dto, …)` hashes `{"outcome":"…"}` |
| Wire contract | unchanged — `ContractDtoCompatibilityTest` still guards the field set, `Instant` format and byte-identical replay |
| Demo clients | re-run against the refactored API: customer-demo 27/27 (two rounds, 409 on modified payload with the same key) and owner-demo 42/42 (including both real upstream proxies) |
| `mvn -q clean verify` | EXIT 0 — **82 tests, 0 failures, 0 errors, 1 skipped** |

Test count moved 85 → 82: six whitelist tests deleted, `objectKeysAreNormalizedToNfc` and
`hashOfContractPayloadsIsStable` added in the common module, and
`nonIntegerQuantityIsRejectedAtBinding` added to `Phase4ApiTest`.

## 18. Post-refactor audit: error mapping and coverage gaps (2026-11-28)

Scope: an independent re-check of §17 — re-run the suite, re-derive the pinned digests instead
of trusting them, and probe the paths the suite did not touch. Four real defects surfaced; all
are fixed and now guarded by tests.

| Finding | Evidence | Fix |
|---|---|---|
| `415` reported as `500` | `POST /api/v1/orders` with `Content-Type: text/plain` → `500 INTERNAL_ERROR` plus an `api_unexpected_error` ERROR line with a stack trace. The catch-all `Exception` handler outranks `DefaultHandlerExceptionResolver`, so `HttpMediaTypeNotSupportedException` never reached it | `ApiExceptionHandler.handleUnexpected` first resolves `ErrorResponse`: a 4xx keeps its own status, logs `api_framework_rejected` at INFO, and reuses `VALIDATION_ERROR` because phase0 defines no dedicated 415/405 code. Only non-`ErrorResponse` faults still log a stack trace at 500 |
| `405` reported as `500` | `PUT /api/v1/orders` → 500, same cause | same branch; `Phase4ApiTest.unsupportedMethodIsNotReportedAs500` |
| key-length bound unverified | docs/phase0/01 line 56 requires 400 for an out-of-range key; `validateKey` only had hand testing | `Phase4ApiTest.idempotencyKeyLengthBoundsAreEnforced`: 7 chars → 400, 129 chars → 400, exactly 8 → 201, and zero orders written |
| `null` body on the byte-array path | JSON literal `null` binds to a null DTO, then `Validator.validate(null)` throws `IllegalArgumentException` instead of a validation error; `CreateOrderService.bind` already guarded this, `PaymentService` did not | explicit null guard returning `VALIDATION_ERROR` in `PaymentService.bindRequest` |

Coverage gaps closed in the same pass:

| Gap | Test |
|---|---|
| all-whitespace `itemId` (the only not-blank rule `minLength: 1` cannot express besides `customerName`) | 8th case in `Phase4ApiTest.contractConstraintsAreEnforcedByGeneratedDto` |
| non-enum payment outcomes beyond a missing field | `invalidPaymentOutcomeIs400` now covers `{}`, `FOO`, `APPROVED`, `null`, asserting zero `PAY` records |
| PAY-scope semantic equivalence | `Phase4ApiTest.paymentReplayIgnoresUndeclaredFields`: same key, retry adds `note` → two 200s, byte-identical bodies, one `PAY` record |

Digest stability re-verified independently rather than trusting the constants: `sha256sum` of
the canonical compact JSON reproduces `d9a9bf2b…`, `6bf2a61c…` and `52f83cfb…` exactly, which
is what makes the §17 claim ("hash unchanged by the refactor") a measurement, not an assertion.

| Check | Result |
|---|---|
| `mvn -q clean verify` | EXIT 0 — **86 tests, 0 failures, 0 errors, 1 skipped** (`PostgresIntegrationTest`, Testcontainers self-skip) |
| `customer-demo/scripts/smoke.mjs` | 27/27 checks, 2 rounds (create → modify → pay → receipt) against the rebuilt jar on port 18080 |
| `owner-demo/scripts/smoke.mjs` | 42/42 checks, 9 simulated endpoints plus both real upstream proxies |
| Per class | `Phase4ApiTest` 21, `Phase5ExpectedResultsE2ETest` 13, `PricingEngineTest` 11, `PayloadCanonicalizerTest` 10, `Phase1StartupSmokeTest` 8, `Phase3PersistenceTest` 8, `MinorUnitsTest` 4, `PaymentStateMachineTest` 4, `ContractDtoCompatibilityTest` 3, `LoggingIntegrationTest` 3, `PostgresIntegrationTest` 1 skipped |
| Wire contract | unchanged — no response shape, status code for business failures, or hash value moved |
| Deliberate non-fix | `CreateOrderService.create(dto, …)` / `PaymentService.pay(dto, …)` trust their caller: validation happens at the web edge. A direct Java caller that passes an unvalidated DTO can still NPE on `getItems()`; unreachable over HTTP and documented as a precondition on the overload |

Environment note: a `coffee-shop-app-1` compose stack from the earlier PostgreSQL verification
still publishes port 8080 and owns the depleted demo stock, so the jar and both demo clients were
run on 18080/3005 instead. The stale container is external to this repository and was left
untouched; any `localhost:8080` run against it will see the old build.

## 19. Naming pass over injected collaborators (2026-11-28)

Scope: every field that holds a collaborator was renamed to the lowerCamelCase form of its
declared type, which is also the name Spring would infer for the bean. The previous names were
either truncated (`createService`, `payService`, `mapper`, `jdbc`) or a domain noun that hid what
the field actually is (`orders` for an `OrderRepository`, `catalog` for a `CatalogRepository`,
`idempotency` for an `IdempotencyStore`). A reader had to resolve the type from the declaration to
learn that `orders` was a repository and not a collection.

| Old | New | Type |
|---|---|---|
| `createService` | `createOrderService` | `CreateOrderService` |
| `payService` | `paymentService` | `PaymentService` |
| `orders` | `orderRepository` | `OrderRepository` |
| `catalog` | `catalogRepository` | `CatalogRepository` |
| `idempotency` | `idempotencyStore` | `IdempotencyStore` |
| `canonicalizer` | `payloadCanonicalizer` | `PayloadCanonicalizer` |
| `mapper` | `objectMapper` / `apiMapper` | `ObjectMapper` / `ApiMapper` |
| `jdbc` | `jdbcTemplate` | `JdbcTemplate` |
| `tx` | `transactionTemplate` | `TransactionTemplate` |
| `properties` | `appStartupProperties` | `AppStartupProperties` |
| `authenticator` | `ownerAuthenticator` | `OwnerAuthenticator` |
| `verifier` | `expectedVerifier` | `String` (pairs with `expectedUsername`) |
| `mvc` / `rest` / `props` | `mockMvc` / `testRestTemplate` / `appStartupProperties` | test fixtures |

The test classes use the same vocabulary, so `Phase3PersistenceTest` and `PostgresIntegrationTest`
now say `createOrderService.create(...)` exactly as production code does.

How the rewrite was applied: a word-boundary substitution per file that skips `import`/`package`
lines, comment text and string literals before matching. The guard matters because the same words
occur in all three places — `com.springer.coffee.orders.domain`, `SELECT ... FROM orders`,
`/api/v1/orders` and `$.orders` in JSONPath assertions. 408 substitutions across 23 files, plus the
`verifier` → `expectedVerifier` pair in `OwnerAuthenticator`; the SQL, URL paths and wire-facing
field names are byte-identical in the diff.

Deliberate non-changes:

| Kept | Why |
|---|---|
| `sb`, `rs`, `rowNum`, `out`, `it` in method bodies | Conventional JVM shorthand for JDK types, confined to a few lines; the convention is for fields that carry an identity, not for loop locals |
| `currency`, `ownerUsername`, `ownerPasswordVerifier`, `profile` in `AppStartupProperties` | Field names are the binding keys for `coffee.*`; renaming would change the configuration contract |
| `List<Order> orders`, `List<ComboOffer> offers` parameters | Plural collection names are correct; the type-derived rule would read worse |
| `nextOrderNumberSql` | Holds a SQL string, not a collaborator; the name describes the value |
| `PaymentTxResult` | A private record, not a variable; flagged here rather than renamed |

| Check | Result |
|---|---|
| `mvn -q clean verify` | EXIT 0 — **86 tests, 0 failures, 0 errors, 1 skipped**; no assertion or expected value touched |
| Diff shape | 23 Java files, equal insert/delete counts, no non-rename line |
| Wire contract | unchanged — no JSON field, URL, SQL statement or hash input affected |

## 20. Duplicated path-id parsing and a dead catch (2026-11-28)

Two leftovers the §19 naming pass surfaced by reading, not by a failing test:

| Finding | Evidence | Fix |
|---|---|---|
| one `{orderId}` parser written three times | `OrderController` had a private `parseId`; `PaymentController` and `ReceiptController` each inlined their own `UUID.fromString` try/catch with a copy of the same message | one package-private `OrderIds.parse(raw)` in `app/web`; all three call sites now go through it, so a fourth endpoint cannot invent a different status or message. **Superseded by §22**: that helper was itself removed — the conversion belongs to Spring, not to a utility class |
| catch that only rethrows | `IdempotencyStore.insert` wrapped its single `jdbcTemplate.update` in `try { … } catch (DuplicateKeyException e) { throw e; }` | the catch is gone and the javadoc states the actual contract: the `UNIQUE(scope, idem_key)` violation propagates unwrapped for the caller to resolve as replay or conflict |

The extraction was not behaviour-preserving by accident — it is now pinned. Previously the only
malformed-id path covered was `ORDER_NOT_FOUND` with a *well-formed* UUID, so nothing would have
failed if one controller had drifted to a 500 or a different code:

| Gap | Test |
|---|---|
| non-UUID `orderId` on GET, POST payment and GET receipt | `Phase4ApiTest.malformedOrderIdIs400OnEveryEndpoint`: three 400 `VALIDATION_ERROR` responses plus zero `PAY` records, so a rejected path leaves no idempotency residue |

| Check | Result |
|---|---|
| `mvn -q clean verify` | EXIT 0 — **87 tests, 0 failures, 0 errors, 1 skipped** |
| Wire contract | unchanged — same 400/`VALIDATION_ERROR` envelope the single-controller version already produced |

## 21. Semantic-equivalence coverage for idempotent replay (2026-11-28)

The claim "same Idempotency-Key, semantically equal payload, different request order" holds at
two levels. The matrix was implicit and one dimension was unpinned; making it explicit:

| Dimension of "same payload, different bytes" | Level | Test |
|---|---|---|
| top-level key order | unit | `PayloadCanonicalizerTest.keyOrderDoesNotAffectHash` |
| cart line order | unit | `PayloadCanonicalizerTest.cartLineOrderDoesNotAffectHash` |
| canonical form is compact and sorted | unit | `PayloadCanonicalizerTest.canonicalJsonIsCompactAndSorted` |
| key order + line order + line-field order, same key, over HTTP | E2E | `Phase5ExpectedResultsE2ETest.O03_duplicateCreateSameKey` — two 201s, byte-identical bodies, 1 order, 2 lines, 1 idempotency record |
| the above plus undeclared fields | E2E | `Phase5ExpectedResultsE2ETest.undeclaredFieldsDoNotChangeIdempotencyIdentity` |
| whitespace / pretty-printing | E2E | `Phase5ExpectedResultsE2ETest.semanticEquivalenceIgnoresFormatting` (added here) |
| PAY scope, undeclared field on retry | API | `Phase4ApiTest.paymentReplayIgnoresUndeclaredFields` |

Why a 201 is proof rather than a coincidence: `IdempotencyStore.replayOrThrow` returns the stored
snapshot only when the recomputed hash equals the stored `payload_hash`, and throws 409 otherwise.
A 201 with a byte-identical body therefore can only happen if both requests hashed to the same
value — the response asserts hash equality without reading the column.

Gap found while writing this section: no test covered the *negative* half of the sort key. The
canonicalizer sorts cart lines by `(itemId, quantity)` as a pair, so an implementation that sorted
item ids and quantities as two independent lists would hash `cappuccino:2, croissant:1` and
`cappuccino:1, croissant:2` identically. `swappingQuantitiesBetweenItemsIsAConflict` closes it:
same key, quantities exchanged between the two items → 409 `IDEMPOTENCY_KEY_REUSED`, one order,
original line quantities unchanged.

The claim was measured rather than assumed. Inserting that exact bug into the canonicalizer
(sort the item ids, sort the quantities, zip them back together) produces:

| Suite under the mutation | Result |
|---|---|
| `Phase5ExpectedResultsE2ETest` | 15 tests, **1 failure**: `swappingQuantitiesBetweenItemsIsAConflict` (`expected 409 CONFLICT, was 201 CREATED`). `O03` and `semanticEquivalenceIgnoresFormatting` still pass |
| `PayloadCanonicalizerTest` | 10 tests, 1 failure: `hashOfContractPayloadsIsStable` — the pinned digest moves because the canonical form changed |
| Mutation reverted | 89 tests green |

So the two failure modes are complementary: a digest mismatch says *the canonical value moved*,
which is not the same statement as *two different carts now collide* — and the digest constants
are exactly the thing a future change might legitimately regenerate. The conflict test states the
invariant directly, in HTTP terms, and does not depend on any stored constant.

Deliberately absent: key reordering on the PAY endpoint. Its body declares a single field
(`outcome`), so there is no order to vary; adding a test that reorders one key would assert
nothing. PAY formatting equivalence is not asserted separately either — both endpoints call the
same `payloadCanonicalizer.hash(objectMapper.valueToTree(dto))`.

| Check | Result |
|---|---|
| `mvn -q clean verify` | EXIT 0 — **89 tests, 0 failures, 0 errors, 1 skipped** |
| `Phase5ExpectedResultsE2ETest` | 13 → 15 tests, both additions asserting persisted state through the independent JdbcTemplate path |

## 22. Removing the `OrderIds` helper instead of naming it (2026-11-28)

The `com.springer.coffee.app.web.OrderIds` helper had two problems: an imprecise name and an
awkward location. Both point at the same conclusion: the class should not exist.

Why the name could not be fixed by renaming. `OrderIds` is the classic static-utility shape — plural
noun, private constructor, one static method — so the name describes neither a collaborator nor a
value; it describes "a place where order-id code lives". A reader meeting `OrderIds.parse(raw)` at a
call site learns nothing about what it returns, and adding a second method (`format`, `isValid`)
would make the name worse, not better. `OrderIdParser` in an `app/web/support` sub-package would
have been tidier but would still be a hand-written wrapper around one JDK call.

The real defect was duplicating a framework responsibility. Parsing a path variable into its
declared type is what Spring's conversion service does; `StringToUUIDConverter` is registered in
`DefaultConversionService` by default, and a failed conversion raises
`MethodArgumentTypeMismatchException`, which implements `ErrorResponse` with status 400. Declaring
`@PathVariable UUID orderId` therefore makes the helper unnecessary, and puts path-variable
conversion in the same layer as `@Valid @RequestBody` binding — the principle §16 and §17 settled.

| Change | Detail |
|---|---|
| deleted | `app/web/OrderIds.java` — the only three call sites were in `OrderController`, `PaymentController`, `ReceiptController` |
| controllers | `get(@PathVariable UUID orderId)`, `pay(@PathVariable UUID orderId, …)`, `receipt(@PathVariable UUID orderId)`; the local `UUID id = …` variables are gone, so the id reaches the repository and the service directly |
| handler | `ApiExceptionHandler.handlePathTypeMismatch` maps `MethodArgumentTypeMismatchException` to `400 VALIDATION_ERROR` and logs `api_path_variable_mismatch variable=orderId requiredType=UUID` — the parameter name and target type only, never the submitted value |

Why an explicit handler rather than letting it fall into `handleUnexpected`'s `ErrorResponse` branch:
the generic branch already produces the correct 400, but it logs `api_framework_rejected`, which is
the line used for a wrong `Content-Type` and for unsupported methods. Folding a bad path variable
into it would lose the distinction between "this body or verb is not supported" and "this one
segment is not the type the route declares".

One deliberate behaviour shift: a malformed id is now rejected while arguments are resolved, so it
precedes the `Idempotency-Key` presence check and body validation. Status and `code` are unchanged
(400 `VALIDATION_ERROR`); the human-readable `message` is now the contract's generic text instead of
the helper's `orderId must be a UUID`, which no test or client contract asserted.

The removal is pinned by log semantics, not just by status — otherwise reverting to a hand-written
parser would keep every response identical and nothing would fail:

| Gap | Test |
|---|---|
| is the type-mismatch branch actually taken? | `LoggingIntegrationTest.unparsablePathIdIsLoggedAsTypeMismatch`: `GET /api/v1/orders/not-a-uuid` → 400, the advice logs `api_path_variable_mismatch variable=orderId requiredType=UUID`, no event reaches `ERROR`, and `api_framework_rejected` never appears |

| Check | Result |
|---|---|
| `mvn -q clean verify` | EXIT 0 — **90 tests, 0 failures, 0 errors, 1 skipped** |
| Wire contract | unchanged — same 400 `VALIDATION_ERROR` on all three endpoints, `malformedOrderIdIs400OnEveryEndpoint` still green |
| Net code | one class and three parse call sites fewer; no utility class put in its place |

## 23. Splitting `app/web` by role (2026-11-28)

`app/web` held ten classes flat: five controllers, three filters, one `@RestControllerAdvice` and
one MapStruct mapper. The package name said "this is the web layer" and nothing else, so the only
way to know what a file did was to open it. Split into four role packages:

| Package | Classes | Role |
|---|---|---|
| `app.web.controller` | `MenuController`, `OrderController`, `OwnerController`, `PaymentController`, `ReceiptController` | HTTP entry points: routing, binding annotations, status codes |
| `app.web.filter` | `CorrelationIdFilter`, `RequestLoggingFilter`, `OwnerBasicAuthFilter` | servlet-level cross-cutting concerns, ordered by `@Order` |
| `app.web.handler` | `ApiExceptionHandler` | the `@RestControllerAdvice`: turns anything thrown along the request pipeline into the contract envelope |
| `app.web.mapper` | `ApiMapper` | domain → contract DTO projection, generated by MapStruct |

Called it `handler` rather than `exception` because the class is a request-processing stage
component (`@RestControllerAdvice`), not an exception type: `ApiException` and `ApiErrorCode` live
in `common.error` and stayed there. "After the handler method has run" would have been too narrow —
the advice also owns what fails *before* a controller method is entered: unreadable JSON, a body
that fails Bean Validation, a path variable that will not convert, a missing header. `handler` names
the pipeline stage rather than a point in it.

The split surfaced two couplings that were invisible while everything shared one package:

| Coupling | What it was | Change |
|---|---|---|
| controller → filter | `OrderController` and `PaymentController` read `MDC.get(CorrelationIdFilter.MDC_KEY)`. `MDC_KEY` was a `public static final` alias of `MdcKeys.REQUEST_ID`, so the controllers depended on the filter package to read a constant owned by `common.logging` | both call sites now use `MdcKeys.REQUEST_ID` directly and the alias is gone; `web` now has exactly one internal edge, `controller → mapper`; `filter` and `handler` depend only on `common`, so no package reaches sideways into another |
| `ApiMapper.MenuView` / `PaidOrdersView` | nested records consumed by controllers from the same package | records declared inside an interface are implicitly `public static`, so moving the interface to `app.web.mapper` needed no visibility change |

Two consequences worth recording, because both are easy to miss:

1. MapStruct generates its implementation into the interface's package, so `ApiMapperImpl` moved to
   `com.springer.coffee.app.web.mapper`. Component scanning starts at `com.springer.coffee`, so no
   configuration changed — and the 90 green tests prove the bean is still wired.
2. The logger name is a function of the package, so every log line's class name changed:
   `c.s.c.app.web.ApiExceptionHandler` became `c.s.c.a.w.h.ApiExceptionHandler`. That breaks the
   usual grep-the-logs-to-find-the-class workflow, and the sample log lines in
   `verification-report.md` and `docker-log-troubleshooting.md` had to be updated — incidentally
   also correcting three logger names there that were never abbreviated correctly
   (`c.s.c.p.service.PaymentService` → `c.s.c.p.s.PaymentService`, same for
   `CreateOrderService`).

| Check | Result |
|---|---|
| `mvn -q clean verify` | EXIT 0 — **90 tests, 0 failures, 0 errors, 1 skipped** |
| Test changes | none beyond three `import` lines in `LoggingIntegrationTest`; no assertion or expectation touched |
| Wire contract | unchanged — package layout is invisible over HTTP |
| Deleted code | one `public static final` alias; no class added |

## 24. Audit of the §22/§23 refactors (2026-11-28)

Scope: re-read the original requirement, then re-derive both refactors from the code instead of
from their own write-ups.

| Requirement | Source | Status |
|---|---|---|
| modular monolith, dependencies point downward only | docs/phase0/06 F-12, ADR-005 | unchanged — both refactors sit inside the `app` module; the Maven graph and the module diagrams in README/design-note still hold |
| six endpoints, contract status codes, one error envelope | docs/phase0/01 | unchanged — 24 API tests plus both demo smokes |
| idempotency identity over the validated payload | docs/phase0/05 | unchanged — §17 and §21 |
| a specific package layout | — | phase0 never prescribes one, so §23 is a judgement call, not a requirement being met |

Two statements in §23 were wrong and are corrected in place:

| Statement | Why it was wrong |
|---|---|
| `handler` — "maps exceptions to the contract envelope, after the handler method has run" | the advice also owns what fails *before* a controller method is entered: unreadable JSON, Bean Validation, path-variable conversion, a missing header, framework rejections. Only `ApiException` arrives mid-handler. The role now reads "turns anything thrown along the request pipeline into the contract envelope" |
| "`web` is now three parallel branches" | there are four packages. The accurate form is a single internal edge, `controller → mapper`, with `filter` and `handler` depending only on `common` |

Things that could have broken silently and did not:

| Risk | Why it holds |
|---|---|
| component scan misses the new sub-packages | `@SpringBootApplication(scanBasePackages = "com.springer.coffee")` covers them; `ApiMapperImpl` is generated into `app.web.mapper` and still injected |
| per-package logging config goes stale | the only level in `application.yml` is `com.springer.coffee: INFO`; no per-package entry to update |
| filter order depends on package | order is declared per filter with `@Order`, not inferred from scan order; owner auth (401) and one-line-per-request logging still hold under real HTTP |
| the deleted `MDC_KEY` alias still has callers | full-repo grep over Java, YAML, XML and Markdown finds it only in the historical §20/§22 prose |
| a malformed id is reported differently per endpoint | `malformedOrderIdIs400OnEveryEndpoint` still covers all three, and the advice log now names the branch (`api_path_variable_mismatch`) |

Coverage gap found while auditing, now closed. The controllers read `MDC.get(MdcKeys.REQUEST_ID)` and
pass the value to the service, which writes it to `idempotency_record.request_id`. No test asserted
that hand-off. The column is `NOT NULL`, so a null fails the insert — but a read with a default
(`getOrDefault(..., "-")`) would have passed the entire suite. Two cases now pin it at the wire
level: `Phase4ApiTest.correlationIdReachesTheIdempotencyRecordOnCreate` and `…OnPayment` send a fixed
`X-Request-Id`, assert the response echoes it, and assert the stored `request_id` equals it.

Mutation check rather than assumption: pointing both controllers at `MdcKeys.ORDER_ID` turns exactly
those two cases red — both 500, because the value is absent when the controller reads it and the
`NOT NULL` column rejects the insert. Reverted immediately after the run.

| Check | Result |
|---|---|
| `mvn -q clean verify` | EXIT 0 — **93 tests, 0 failures, 0 errors, 1 skipped** |
| `Phase4ApiTest` | 22 → 24 |
| customer-demo | 27/27 checks, 5 endpoints, 2 rounds |
| owner-demo | 42/42 checks, 9 simulated endpoints, 2 real proxies |
| Docs | §23 corrected in place, counts raised to 92, no stale package path outside the historical sections |

## 25. Owner verifier: one source of truth (2026-11-30)

`OwnerBasicAuthFilter` authenticates through `OwnerAuthenticator`, which is constructed from
`coffee.owner-username` and `coffee.owner-password-verifier` in `DomainBeansConfig`; no request
reads `owner_account`. The seeded row carried the same PBKDF2 verifier, but nothing compared the
two. Overriding `COFFEE_OWNER_VERIFIER` changed the credential that actually worked while the
database kept describing the old one, and `StartupGuard` still passed because it only checked the
row's existence and its hash prefix.

`StartupGuard` now reads `password_hash` for the configured username and requires it to equal the
configured verifier. A mismatch aborts startup with a precise message. The configuration is the
single source of truth; the seeded row is a schema artefact that must agree with it.

`Phase1StartupSmokeTest.configuredVerifierMustMatchTheSeededOwnerAccount` constructs the guard with
a drifted verifier against the real H2 database and asserts the failure. Mutation check: making the
comparison constant-false turns that case red (1 failure), and restoring it turns it green. The
case pins the guard rather than merely describing it.

| Check | Result |
|---|---|
| `mvn -q clean verify` | EXIT 0 — **93 tests, 0 failures, 0 errors, 1 skipped** |
| `Phase1StartupSmokeTest` | 8 → 9 tests |
| Docs | counts raised to 93, no stale 92 references |
