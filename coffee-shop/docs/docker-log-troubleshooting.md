# Investigating `coffee-shop-app` logs in Docker Compose

This runbook records the exact steps used to inspect a running Compose deployment when the
application needs to be observed rather than restarted. It applies to the two-container
setup defined in `docker-compose.yml`:

| Compose service | Typical container name | Purpose |
|---|---|---|
| `app` | `coffee-shop-app-1` | Spring Boot application, `java -jar app.jar` |
| `db` | `coffee-shop-db-1` | PostgreSQL 15, data in the `pgdata` volume |

All commands below are written for **PowerShell on Windows**. They also work in Bash with
the same Docker arguments.

---

## 1. Identify the container first

```powershell
docker ps
docker ps --format "table {{.ID}}\t{{.Names}}\t{{.Status}}\t{{.Ports}}"
```

Example output that triggered this investigation:

```text
CONTAINER ID   IMAGE           COMMAND              STATUS        PORTS                         NAMES
63b3ce02bbdd   coffee-shop-app "java -jar app.jar"  Up 25 hours   0.0.0.0:8080->8080/tcp        coffee-shop-app-1
aa7d16c0b2cc   postgres:15...  "docker-entrypoint"  Up 25 hours   0.0.0.0:5432->5432/tcp        coffee-shop-db-1
```

Use the **container name** with `docker logs`; use the **service name** (`app`) with
`docker compose logs`. From inside the `coffee-shop` directory, `docker compose ps` shows
the same mapping if Compose derived a different project prefix.

---

## 2. Follow logs in real time

```powershell
# Everything since container start, then keep following
docker logs -f coffee-shop-app-1

# Recommended for a container that has been up for hours: last 200 lines, then follow
docker logs -f --tail 200 coffee-shop-app-1

# Compose equivalent (run from the coffee-shop directory)
docker compose logs -f --tail 100 app
```

`Ctrl+C` stops following only. It does **not** stop the JVM or the container.

> Do **not** use `docker attach coffee-shop-app-1` for read-only observation. Attach connects
> the terminal to the process's stdin/stdout; `Ctrl+C` there sends SIGINT to the JVM and can
> stop the container. `docker logs` is the safe, read-only path.

If `docker ps -a` shows `Exited (130)`, the JVM received SIGINT — typically from
`docker attach` followed by `Ctrl+C`, or from interrupting a foreground `docker compose up`.
Data is safe (PostgreSQL is a separate container with a named volume). Restart it with:

```powershell
docker compose start app
```

---

## 3. Narrow the window and filter

```powershell
# Last 10 minutes, no follow
docker logs --since 10m coffee-shop-app-1

# Absolute time window
docker logs --since 2026-11-28T01:00:00 --until 2026-11-28T01:30:00 coffee-shop-app-1

# Add timestamps to every line
docker logs -t --tail 100 coffee-shop-app-1

# Follow and filter. Docker writes to both stdout and stderr, so 2>&1 is required in PowerShell.
docker logs -f --tail 200 coffee-shop-app-1 2>&1 | Select-String "ERROR|WARN|payment_approved|order_created"
```

Without `2>&1`, PowerShell only forwards one of the two streams and WARN/ERROR lines can
appear to be missing.

---

## 4. Correlate one HTTP request with one log line

Every response carries `X-Request-Id` (the demo UI also shows it in its API activity panel).
That same value appears in the MDC bracket of each structured log line and in the
`idempotency_record.request_id` column.

```powershell
# 1. Capture the request id (curl.exe avoids the PowerShell curl alias)
curl.exe -i http://localhost:8080/api/v1/menu

# 2. Find every line belonging to that request
docker logs --tail 500 coffee-shop-app-1 2>&1 | Select-String "b9f0f6c2-3f0e-4a6f-9f1b-2e2f8f4c1a77"
```

Expected shape of a current build's line:

```text
2026-11-28T01:31:00.290+08:00 INFO  [req-123|order-uuid|PAY|pay-key] c.s.c.p.service.PaymentService - payment_approved orderId=... version=1
2026-11-28T01:31:00.301+08:00 INFO  [req-123|||] c.s.c.app.web.RequestLoggingFilter - http_request method=POST path=/api/v1/orders/.../payments/mock status=200 durationMs=41 outcome=SUCCESS
```

The bracket order is fixed: `requestId | orderId | idemScope | idemKey`, with `-` for empty
fields. Business events worth filtering on: `http_request`, `order_created`,
`payment_approved`, `payment_declined`, `payment_noop_after_paid`, `api_rejected`,
`idempotency_replay`.

---

## 5. Read the application's rolling file inside the container

Console output is only one of two appenders. The same lines are written to
`/app/logs/coffee-shop.log` (`WORKDIR /app` in the Dockerfile plus the default
`coffee.logging.directory=logs`).

```powershell
docker exec -it coffee-shop-app-1 sh -c 'tail -f /app/logs/coffee-shop.log'
```

Rotation: 10 MB per file, 14 days, 100 MB total cap. Set `COFFEE_LOG_DIR` to relocate it.

**Important:** `docker-compose.yml` does not bind-mount this directory, so the file lives in
the container's writable layer and disappears when the container is removed. To keep it on
the host, add under the `app` service:

```yaml
    volumes:
      - ./logs:/app/logs
```

---

## 6. Symptom: the logs do not contain request ids or business events

If `docker logs` shows lines like this instead:

```text
2026-11-26T16:55:02.489Z INFO  [] c.s.coffee.app.CoffeeShopApplication - Started CoffeeShopApplication ...
```

the running container was built from the **old image**. `docker compose up --build` rebuilds
the image but does not necessarily recreate an already-running container when the resulting
image ID is unchanged or the build was not re-run after the code change. Check this by
looking for the structured MDC bracket and the `http_request` event.

Recreate only the app container:

```powershell
docker compose up --build --force-recreate app
```

This does not touch `db`; the `pgdata` volume keeps all orders and idempotency records. Then
re-check:

```powershell
docker logs -f --tail 100 coffee-shop-app-1
```

A fresh start should additionally show:

```text
... DbMigrate - Successfully applied 2 migrations to schema "public", now at version v2
... StartupGuard - StartupGuard OK: profile=default, currency=USD, items=3, activeOffers=1, owner=***
... Tomcat started on port 8080 (http) with context path ''
```

Note that Compose runs the **default** profile (PostgreSQL), not `local`; the local-only H2
TCP server on port 9092 is therefore not started in this container.

---

## 7. Quick reference

| Goal | Command |
|---|---|
| List containers | `docker ps` |
| Follow live logs | `docker logs -f coffee-shop-app-1` |
| Follow with history | `docker logs -f --tail 200 coffee-shop-app-1` |
| Follow via Compose | `docker compose logs -f --tail 100 app` |
| Last 10 minutes | `docker logs --since 10m coffee-shop-app-1` |
| Filter in PowerShell | `docker logs -f coffee-shop-app-1 2>&1 \| Select-String "ERROR\|WARN"` |
| Watch the rolling file | `docker exec -it coffee-shop-app-1 sh -c 'tail -f /app/logs/coffee-shop.log'` |
| Pick up a new image | `docker compose up --build --force-recreate app` |
| Stop following | `Ctrl+C` (container keeps running) |

---

## 8. Why this matters for the interview

Being able to answer "a request failed — walk me through your diagnosis" is part of the
engineering signal:

1. Get the request id from the response header or the demo activity panel.
2. `docker logs --tail 500 <container> | Select-String "<requestId>"` to see the full path.
3. Read the stable error code in `api_rejected` rather than guessing from an HTTP status.
4. Check the preceding `http_request` line for status and latency.
5. If those lines do not exist, suspect an outdated image before suspecting the code.

This avoids the two weakest answers: "I would add `System.out.println`" and "I would restart
the container and hope it goes away".
