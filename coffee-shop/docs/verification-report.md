# Verification report

Generated during Phase 5. All commands run from `coffee-shop/`. Java 17 / Maven 3.9.9 / Windows 11.

## 1. Command results

| Command | Result | Evidence |
|---|---|---|
| `mvn -q -DskipTests compile` | EXIT 0 | all six modules compiled |
| `mvn -q clean verify` | EXIT 0 | 68 tests, 0 failures, 0 errors, 1 skipped |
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

## 3. Oracle register (phase0/07-oracle.md)

| Oracle | Covered by | Result |
|---|---|---|
| O01 pricing example + price snapshot | `Phase5OracleE2ETest.O01_pricingExample` | PASS (including catalogue price change => old order unchanged) |
| O02 invalid quantity / item | `Phase5OracleE2ETest.O02_invalidQuantityAndItem` | PASS (400/422, zero orders, zero success records) |
| O03 duplicate create / same key | `Phase5OracleE2ETest.O03_duplicateCreateSameKey` | PASS (byte-identical replay, one order, two lines) |
| O04 same key / different payload | `Phase5OracleE2ETest.O04_duplicateKeyDifferentPayload` | PASS (409, original line quantity 2 intact) |
| O05 declined payment | `Phase5OracleE2ETest.O05_declinedPayment` | PASS (PENDING, version 0, stock 10, receipt 409) |
| O06 success + retries | `Phase5OracleE2ETest.O06_successfulPaymentAndRetry` | PASS (PAID, version 1, stock 8/7, paidAt identical, late DECLINE no-op) |
| O07 last-item race | `Phase5OracleE2ETest.O07_lastItemRace` | PASS (200 + 409, cookie stock 0, exactly one PAID) |
| O08 owner queue / access | `Phase5OracleE2ETest.O08_ownerQueueAndAccess` | PASS (401, 400 for bad status, deterministic order) |
| O09 unpaid receipt | `Phase5OracleE2ETest.O09_unpaidReceipt` | PASS (409 ORDER_NOT_PAID) |
| O10 payment key conflict | `Phase5OracleE2ETest.O10_paymentKeyConflict` | PASS (409, PAID, version 1) |
| O11 create-time stock shortage | `Phase5OracleE2ETest.O11_createTimeStockShortage` | PASS (409, no order, stock unchanged) |
| Contract error shape | `Phase5OracleE2ETest.contract_shapeOfEveryErrorFollowsApiErrorSchema` | PASS (code/message textual) |

## 4. Test suite breakdown (68 total, 1 skipped)

| Class | Tests | Note |
|---|---|---|
| `Phase5OracleE2ETest` | 12 | real HTTP on random port + independent DB assertions |
| `Phase4ApiTest` | 12 | MockMvc, all six endpoints |
| `PricingEngineTest` | 11 | pure pricing rules |
| `Phase3PersistenceTest` | 8 | service + DB, concurrency |
| `Phase1StartupSmokeTest` | 8 | config fail-fast, seed, health |
| `PayloadCanonicalizerTest` | 8 | semantic idempotency hashing |
| `MinorUnitsTest` | 4 | integer money arithmetic |
| `PaymentStateMachineTest` | 4 | PAID absorbing state |
| `PostgresIntegrationTest` | 1 skipped | needs Docker daemon |

## 5. Root causes fixed during this phase (not masked by expectation edits)

1. `spring-boot:run` on the reactor root failed with "Unable to find a suitable main class" — the main class lives in the `app` module. Build and run the packaged jar instead; README documents this.
2. `spring-boot:run -pl app` without `-am` could not resolve sibling module jars — again, the packaged-jar path is the reliable single command.
3. Background server processes do not survive across separate shell invocations in this environment — the live smoke was therefore executed within a single shell invocation that started the server, ran the script, and stopped it. This is an environment constraint, not an application defect.

## 6. NOT_RUN / UNKNOWN

- Real PostgreSQL via Testcontainers: not executed locally because the Docker daemon cannot start (host security policy blocks `wsl.exe`). The test compiles and self-skips via `@Testcontainers(disabledWithoutDocker = true)`. Run `mvn verify` on a Docker-enabled machine to execute it.
- Full OpenAPI schema validation (e.g. strict `additionalProperties: false` checks): only the `ApiError` shape is asserted; the rest is covered by field-level JSONPath assertions against the contract's required fields.
- Isolation-level tuning under sustained load, multi-instance clock skew, real async payment provider callbacks: out of scope, see `../phase0/07-oracle.md`.
