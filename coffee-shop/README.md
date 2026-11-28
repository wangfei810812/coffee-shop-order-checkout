# Coffee Shop — Order & Checkout API slice

Senior backend take-home: a **modular monolith** implementing the Order and Checkout vertical slice.
Java 17 · Spring Boot 3.2.2 · PostgreSQL 15 (production target) · H2 PostgreSQL-mode (local verification) · Flyway · Maven multi-module.

> Scope is deliberately narrow: correctness, persistence, API compatibility, tests and reproducible startup
> are prioritised over feature breadth. See `docs/phase0/INDEX.md` for the contract-first work that preceded code.

## Module map (ADR-005)

```mermaid
graph TD
    APP[app<br/>HTTP adapters + wiring] --> API[api<br/>generated DTOs]
    APP --> CAT[catalog]
    APP --> ORD[orders]
    APP --> PAY[payment]
    APP --> OWN[owner]
    ORD --> CAT
    PAY --> ORD
    PAY --> CAT
    OWN --> CMN[common]
    ORD --> CMN
    CAT --> CMN
    PAY --> CMN
```

Dependencies point downward only — no cycles. `common` is the shared kernel.

### Contract-generated DTOs (`api` module)

`contract/openapi.yaml` is the single source of truth for the wire format.
`openapi-generator-maven-plugin` generates model classes into `api/target/generated-sources`
at `generate-sources` time (models only — no API interfaces, no supporting files).
Only `app` depends on `api`: the domain modules stay framework-free and never see DTOs.

`modelNamePrefix=Api` names the generated classes `ApiOrder`, `ApiMenuItem`, etc., so the
web layer can import both a DTO and its same-named domain record by short name — no fully
qualified names and no `Entity` suffix on the domain model. The `ApiError` schema has a
`modelNameMappings` entry to avoid the double prefix `ApiApiError`.

`contract/openapi.yaml` is kept identical to the task-supplied `docs/reqs/openapi-draft.yaml`;
the wire format matches `docs/reqs/reference_fixtures.json` exactly — no extra `nameSnapshot` or
`version` fields. The domain's internal `PricedLine.nameSnapshot` maps to the contract's
`OrderLine.name`, and the optimistic-lock version stays internal.

`format: date-time` is mapped to `java.time.Instant` (not `OffsetDateTime`) so serialisation
stays byte-identical to the previous `Instant.toString()` output.

`ApiMapper` is a MapStruct interface: its implementation is generated at compile time from
typed domain records/objects, so there is no hand-written `JsonNode` traversal and a new
schema field without a matching source fails the build. Request bodies are bound to generated
DTOs with `@Valid`; the validated DTO's projection is the semantic idempotency hash input, so
undeclared fields and non-integer quantities never reach the hash. On replay the stored JSON
snapshot is deserialised back into the typed aggregate and goes through the same mapper,
keeping first-call and replay output byte-identical. `ContractDtoCompatibilityTest` guards both
aliases, the date format, and byte-identical idempotency replay.

## Quick start (no Docker required — local verification profile)

```bash
cd coffee-shop
mvn clean verify                      # compiles + 92 tests (1 Testcontainers test skips without Docker)
mvn -q -DskipTests install             # installs sibling modules into the local Maven repo
java -jar app/target/app-1.0.0-SNAPSHOT.jar --spring.profiles.active=local
# service on http://localhost:8080
curl -s http://localhost:8080/actuator/health
BASE=http://localhost:8080 bash scripts/smoke.sh
```

> Why the jar instead of `mvn spring-boot:run`: the executable main class lives in the `app`
> module, and `spring-boot:run -pl app` cannot resolve sibling module jars unless `-am` is
> used with the reactor. The packaged jar is the single reliable command.

### Windows PowerShell 5.1

The commands above are Bash syntax. In PowerShell, `BASE=... bash ...` is **not** valid —
it is parsed as a command name and fails with `CommandNotFoundException`. Use either the
native PowerShell smoke script (recommended on Windows) or set the variable first:

```powershell
cd coffee-shop
mvn clean verify
mvn -q -DskipTests install
java -jar app\target\app-1.0.0-SNAPSHOT.jar --spring.profiles.active=local
```

In a second PowerShell terminal:

```powershell
.\scripts\smoke.ps1
# or with a non-default port:
.\scripts\smoke.ps1 -Base http://localhost:18080
# if the execution policy blocks local scripts:
powershell.exe -ExecutionPolicy Bypass -File .\scripts\smoke.ps1

# To run the Bash script from PowerShell instead, set the env var first:
$env:BASE = "http://localhost:8080"
bash scripts/smoke.sh
```

> Also note: in Windows PowerShell, `curl` is an alias for `Invoke-RestMethod` and does not
> accept Bash-style flags. Use `curl.exe`, `Invoke-RestMethod`, or the scripts above.

### Inspect the local H2 database from IntelliJ

The local profile starts an H2 TCP server inside the application JVM on port 9092, so
IntelliJ's Database tool sees the same in-memory schema and rows as the running app. A direct
`jdbc:h2:mem:coffee` connection from the IDE would create a separate, empty database.

| Field | Value |
|---|---|
| Driver | H2 |
| URL | `jdbc:h2:tcp://localhost:9092/mem:coffee;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH` |
| User | `sa` |
| Password | empty |

Tables after Flyway: `category`, `combo_offer`, `menu_item`, `orders`, `order_line`,
`idempotency_record`, `owner_account`, `flyway_schema_history`.

The server is local-profile only and binds to localhost. Override the port with
`coffee.local.h2-tcp-port`, for example `--coffee.local.h2-tcp-port=9093`. It is a JVM-wide
singleton, so the multiple Spring test contexts do not race for the same port.

Starting it is best effort: if another local JVM already owns the port (a second IDE run, or
`mvn verify` while you debug), startup logs a warning and continues. The app is never blocked
by a debugging convenience — simply set `coffee.local.h2-tcp-port` to a free port when you
need the inspection connection.

## Quick start (production-shaped, Docker)

```bash
cd coffee-shop
docker compose up --build
curl -s http://localhost:8080/actuator/health
```

Requires a running Docker daemon (used for both the app image and Testcontainers tests).
If Docker is unavailable on the machine, the `local` profile above is the supported fallback.

The image build runs Maven inside the container, so its cost is the dependency download: about
775 artifacts, roughly 120 MB. `/root/.m2/repository` is a BuildKit cache mount, so that download
survives the build and only happens once, and `MAVEN_MIRROR` (set by `docker-compose.yml`,
defaulting to Central in the `Dockerfile`) picks which repository serves it. A rebuild after a
source change is therefore a compile, not a download: ~6 s with no change, under a minute after an
edit, 128 s on a cold cache. To reclaim the cached repository, remove it with
`docker builder prune --filter type=exec.cachemount`.

### Viewing application logs

See [docs/docker-log-troubleshooting.md](docs/docker-log-troubleshooting.md) for the full
runbook: following `coffee-shop-app` logs in real time, filtering in PowerShell, correlating
`X-Request-Id` with log lines, reading the rolling file inside the container, and forcing a
recreate when the running container still uses an older image.

### Troubleshooting: `Internal Server Error ... dockerDesktopLinuxEngine ... v1.46/containers/json`

This means the Compose CLI reached Docker Desktop's Windows named pipe, but the **Linux engine
is not running or is unhealthy** — it is not a Compose-file or API-version problem (API v1.46
is normal for current Docker Desktop). On Windows the engine runs on WSL 2, so a blocked
`wsl.exe` prevents it from starting.

Check from PowerShell (not Git Bash):

```powershell
docker version      # the "Server" section must be present and show a version
docker info         # must exit 0
```

- If `docker version` shows a server, re-run `docker compose up --build`.
- If the server is missing/500 and WSL is blocked by host security policy, use the verified
  `local` profile instead — no Docker required. State this limitation openly during review.
- Do not try to "fix" it by editing `docker-compose.yml` or downgrading the API version;
  neither affects the dead engine.

## Configuration (fail-fast)

Startup aborts with a precise message when any of these are missing or malformed:

| Property | Env override | Purpose |
|---|---|---|
| `coffee.currency` | `COFFEE_CURRENCY` | shop currency, 3 uppercase letters |
| `coffee.owner-username` | `COFFEE_OWNER_USER` | owner demo account |
| `coffee.owner-password-verifier` | `COFFEE_OWNER_VERIFIER` | PBKDF2-SHA256 verifier, never plaintext |
| `spring.datasource.*` | `COFFEE_DB_URL/USER/PASSWORD` | PostgreSQL connection (default profile) |
| `coffee.logging.directory` | `COFFEE_LOG_DIR` | rolling log directory (default `logs`) |

An additional `StartupGuard` verifies seed presence, the owner verifier shape, and that no owner
password is stored in plaintext. This directly addresses the "demo failed to start due to missing
configuration" class of problem.

## Logging & observability

`logback-spring.xml` writes the same structured pattern to the console and to a rolling file:

```
time | level | requestId | orderId | idemScope | idemKey | logger | message | stack
```

- **Console + file**: `<working-dir>/logs/coffee-shop.log` (for example `app/logs` when tests run
  from the `app` module), daily/size-based rollover (10 MB, 14 days, 100 MB cap).
- **Request lifecycle**: one `http_request` line per request with method, path, status, duration and
  outcome; expected 4xx are WARN, 5xx are ERROR.
- **Business milestones**: `order_created`, `payment_approved`, `payment_declined`,
  `payment_noop_after_paid`, idempotency replays and races. State-changing events are logged only
  **after** the transaction commits, so a rolled-back write never appears as success.
- **Correlation**: `X-Request-Id` (or a generated UUID) is in MDC, the response header and the
  idempotency record. `orderId`, `idemScope` and `idemKey` are scoped to the service call and removed
  afterwards.
- **Safety**: incoming request ids are validated before entering logs; credentials, `Authorization`
  headers, query strings and request bodies are never logged. Business errors do not print stack
  traces; only unexpected exceptions do.
- **Levels**: `logging.level.root=INFO`, `com.springer.coffee=INFO`, Spring/Hikari/Validator at
  WARN, Flyway at INFO. Raise a package to DEBUG temporarily when diagnosing
  (`--logging.level.com.springer.coffee=DEBUG`).

## Demo credentials (local testing only)

`owner` / `demo-pass-2026` — Basic auth on `/api/v1/owner/**` only. Never use in production.

## Documentation

- [Design note](docs/design-note.md) — decisions, trade-offs, diagrams, limitations
- [API usage guide](docs/api-usage.md) — sample requests and the error-code register
- [Demo guide](docs/demo-guide.md) — pre-flight, 5-minute script, deep-dive map
- [Verification report](docs/verification-report.md) — commands, expected-result register, test breakdown
- [Design notes](../docs/phase0/discussion-notes.md) — the design questions and how the code answers them
- [ADRs](../docs/phase0/adr/) — phase-0 decision records
- [Contract and expected results](../docs/phase0/INDEX.md) — the specification that preceded code

## Verification status

| Phase | Status | Evidence |
|---|---|---|
| 0 — contract & expected results | DONE | `docs/phase0/` (17 design docs) |
| 1 — reproducible skeleton | DONE | 8 smoke tests; fail-fast config; Flyway seed |
| 2 — domain layer | DONE | 27 pure unit tests |
| 3 — persistence & tx | DONE | 8 service/DB tests incl. last-item race |
| 4 — API layer | DONE | 12 MockMvc tests; 6 endpoints |
| 5 — end-to-end expected results | DONE | 12 real-HTTP tests + live smoke |
| 6 — docs & demo | DONE | English design note, API/demo guides, verification report |
| 7 — design notes | DONE | terms, decision template and answers to the design questions in `docs/phase0/` |

`mvn clean verify`: **92 tests, 0 failures, 0 errors, 1 skipped** (the Testcontainers test
requires a Docker daemon). See `docs/verification-report.md` for the full run record.
