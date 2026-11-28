# Demo guide

Purpose: a 5-minute reviewer demo that never fails for lack of configuration.

## Pre-flight (do this once, before the interview)

```bash
cd coffee-shop
mvn clean verify           # expect: 123 tests, 0 failures, 2 skipped
mvn -q -DskipTests install  # installs sibling modules
java -jar app/target/app-1.0.0-SNAPSHOT.jar --spring.profiles.active=local
```

Wait for `Started CoffeeShopApplication`, then in a second terminal:

```bash
BASE=http://localhost:8080 bash scripts/smoke.sh
```

**Windows PowerShell 5.1:** do not type the Bash command above verbatim — `BASE=...` is parsed
as a command name. Use the native script instead:

```powershell
.\scripts\smoke.ps1                       # defaults to http://localhost:8080
.\scripts\smoke.ps1 -Base http://localhost:18080
powershell.exe -ExecutionPolicy Bypass -File .\scripts\smoke.ps1   # if local scripts are blocked
```

If you prefer the Bash script from PowerShell, set the variable on its own line first:
`$env:BASE = "http://localhost:8080"` then `bash scripts/smoke.sh`.
Remember that `curl` in Windows PowerShell is an alias for `Invoke-RestMethod`; use `curl.exe`
if you write the requests by hand.

Expected final line: `SMOKE OK`. If any config value is missing or malformed, startup aborts
with a precise message from `AppStartupProperties` / `StartupGuard` instead of failing on the
first request.

## Demo script (what to say while doing it)

1. **Menu** — "Prices are integer minor units from the server. The 1+1 offer is active; stock is live."
2. **Create** — "The server computes 1250 − 100 = 1150 and freezes a price snapshot. No stock is touched yet because a declined payment must be non-destructive."
3. **Replay** — repeat the same curl: "Same key, identical body, one order. Now a different body with the same key..." → show `409 IDEMPOTENCY_KEY_REUSED`.
4. **Pay** — "APPROVE is one transaction: lock the order, lock inventory in id order, conditional decrement, transition to PAID, record the success command."
5. **Retry with a new key** — "Still APPROVED, stock unchanged. PAID is absorbing; there is no rollback edge."
6. **Receipt + owner queue** — "Receipt only after PAID. Owner queue is Basic-auth protected and sorted by paidAt then order number."

## If asked to go deeper

| Question | Where to point |
|---|---|
| Why not microservice? | `docs/design-note.md` §2, ADR-005 |
| Why not reserve stock at creation? | ADR-001, ADR-006 |
| How do concurrent approvals behave? | `docs/design-note.md` §4, O07 |
| How is idempotency different from exactly-once? | `docs/design-note.md` §5 |
| What breaks with a real payment provider? | ADR-006 |
| How is the demo reproducible? | `docker-compose.yml`, `application-local.yml`, StartupGuard |

## Configuration reference

| Property | Env | Default |
|---|---|---|
| `coffee.currency` | `COFFEE_CURRENCY` | `USD` |
| `coffee.owner-username` | `COFFEE_OWNER_USER` | `owner` |
| `coffee.owner-password-verifier` | `COFFEE_OWNER_VERIFIER` | demo PBKDF2 verifier |
| `spring.datasource.url` | `COFFEE_DB_URL` | local PostgreSQL |
| `coffee.sql.next-order-number` | — | `nextval` for PG, `NEXT VALUE FOR` for local |

Demo credentials: `owner / demo-pass-2026` (local testing only).
