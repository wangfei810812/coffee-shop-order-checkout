# Coffee Shop — Order & Checkout API slice

Senior backend take-home: a **modular monolith** implementing the Order and Checkout vertical slice.
Java 17 · Spring Boot 3.2.2 · PostgreSQL 15 (production target) · H2 PostgreSQL-mode (local verification) · Flyway · Maven multi-module.

> Scope is deliberately narrow: correctness, persistence, API compatibility, tests and reproducible startup
> are prioritised over feature breadth. See `../phase0/INDEX.md` for the contract-first work that preceded code.

## Module map (ADR-005)

```mermaid
graph TD
    APP[app<br/>HTTP adapters + wiring] --> CAT[catalog]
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

## Quick start (no Docker required — local verification profile)

```bash
cd coffee-shop
mvn clean verify                      # compiles + 68 tests (1 Testcontainers test skips without Docker)
mvn -q -DskipTests install             # installs sibling modules into the local Maven repo
java -jar app/target/app-1.0.0-SNAPSHOT.jar --spring.profiles.active=local
# service on http://localhost:8080
curl -s http://localhost:8080/actuator/health
BASE=http://localhost:8080 bash scripts/smoke.sh
```

> Why the jar instead of `mvn spring-boot:run`: the executable main class lives in the `app`
> module, and `spring-boot:run -pl app` cannot resolve sibling module jars unless `-am` is
> used with the reactor. The packaged jar is the single reliable command.

## Quick start (production-shaped, Docker)

```bash
cd coffee-shop
docker compose up --build
curl -s http://localhost:8080/actuator/health
```

Requires a running Docker daemon (used for both the app image and Testcontainers tests).
If Docker is unavailable on the machine, the `local` profile above is the supported fallback.

## Configuration (fail-fast)

Startup aborts with a precise message when any of these are missing or malformed:

| Property | Env override | Purpose |
|---|---|---|
| `coffee.currency` | `COFFEE_CURRENCY` | shop currency, 3 uppercase letters |
| `coffee.owner-username` | `COFFEE_OWNER_USER` | owner demo account |
| `coffee.owner-password-verifier` | `COFFEE_OWNER_VERIFIER` | PBKDF2-SHA256 verifier, never plaintext |
| `spring.datasource.*` | `COFFEE_DB_URL/USER/PASSWORD` | PostgreSQL connection (default profile) |

An additional `StartupGuard` verifies seed presence, the owner verifier shape, and that no owner
password is stored in plaintext. This directly addresses the "demo failed to start due to missing
configuration" class of problem.

## Demo credentials (local testing only)

`owner` / `demo-pass-2026` — Basic auth on `/api/v1/owner/**` only. Never use in production.

## Verification status

| Phase | Status | Evidence |
|---|---|---|
| 0 — contract & oracle | DONE | `../phase0/` (17 docs) |
| 1 — reproducible skeleton | DONE | 8 passing smoke tests; `mvn clean test` green |
| 2 — domain layer | PENDING | — |
| 3 — persistence & tx | PENDING | — |
| 4 — API layer | PENDING | — |
| 5 — end-to-end oracle | PENDING | — |
| 6 — docs & demo | PENDING | — |
| 7 — interview prep | PENDING | — |

This file will be expanded in Phase 6 with the full API guide, design note links and limitations.
