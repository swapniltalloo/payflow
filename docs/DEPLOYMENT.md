# Deploying PayFlow

Two routes: one server running everything, or a managed platform for the app with hosted databases.

## Before you start

1. Push to GitHub and check that both CI jobs pass. The `docker` job builds the image, starts the production stack and runs the demo against it.
2. Generate one secret per variable: `openssl rand -hex 32`.

## Settings

With `SPRING_PROFILES_ACTIVE=prod`, the application stops at startup if a required setting is missing.

| Variable | Required | Meaning |
|---|---|---|
| `SPRING_PROFILES_ACTIVE` | yes | `prod` |
| `DB_URL` | yes | Must start with `jdbc:postgresql://` |
| `DB_USERNAME`, `DB_PASSWORD` | yes | Database login |
| `JWT_SECRET` | yes | At least 32 characters; changing it logs everyone out |
| `MOCK_WEBHOOK_SECRET` | yes | Signs mock gateway webhooks |
| `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD` | no | Used for rate limiting. Without Redis, also set `RATE_LIMIT_ENABLED=false` so requests do not wait for it |
| `KAFKA_BOOTSTRAP_SERVERS` | no | See "Without Kafka" below |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD` | no | Creates the first admin once; password 12 to 72 characters |
| `PORT` | no | Defaults to 8080 |
| `SANDBOX_ENABLED` | no | `true` turns on the live demo, mock checkout and sample data. See below |
| `RATE_LIMIT_MAX_REQUESTS` | no | Requests per minute and merchant, 240 by default |
| `SWAGGER_ENABLED` | no | `false` hides the API documentation |

### A public demo for your portfolio

Set `SANDBOX_ENABLED=true`, otherwise visitors cannot complete a payment and the **Open the live demo** button is hidden.

With the sandbox on, every merchant can mark their own payments as paid. That is fine while the gateway is a mock. It must be off before a real gateway is connected.

Each visitor to the demo creates a merchant and nine payments, so the database grows slowly.

## Route A: one server with Docker Compose

Use a Linux server with at least 2 GB of memory, with Docker installed and ports 80 and 443 open.

```bash
git clone <your-repository-url> payflow && cd payflow
cp .env.example .env
nano .env                     # replace every value
docker compose -f docker-compose.prod.yml --profile https up -d --build
docker compose -f docker-compose.prod.yml ps
```

The `https` profile starts Caddy, which obtains a certificate for `DOMAIN`. Point the domain's DNS A record at the server first. Without the profile, the app is reachable only from the server itself, on `127.0.0.1:8080`.

Check it:

```bash
curl https://your-domain/health
set -a; source .env; set +a
BASE_URL=https://your-domain bash scripts/demo.sh
```

The demo creates a merchant and a payment in the production database.

**Monitoring (optional):** add `--profile monitoring`. Prometheus and Grafana listen only on the server, so open a tunnel from your computer: `ssh -L 3000:localhost:3000 user@server`, then visit <http://localhost:3000>.

**Update:** `git pull`, then run the same `up -d --build` command. Flyway applies new migrations at startup. There are a few seconds of downtime.

**Back up the database:**

```bash
docker compose -f docker-compose.prod.yml exec -T postgres \
  pg_dump -U payments_user payments_db | gzip > payflow-$(date +%F).sql.gz
```

`docker compose down` keeps your data. `docker compose down -v` deletes it.

## Route B: a managed platform

Any platform that builds a `Dockerfile` works.

1. Create a hosted PostgreSQL database. Turn its URL into JDBC form: `postgres://user:pass@host:5432/db` becomes `DB_URL=jdbc:postgresql://host:5432/db`, with the user and password in their own variables. Many providers also need `?sslmode=require` at the end.
2. Create a Redis instance if you want rate limiting. If it requires TLS, set `SPRING_DATA_REDIS_SSL_ENABLED=true`.
3. Create a web service from the repository and add the variables above.
4. Set the health check path to `/actuator/health/liveness`.

Do not set `MANAGEMENT_SERVER_PORT` or `PUBLIC_METRICS` here. With a single public port, metrics must keep requiring an admin token.

### Without Kafka

Hosted Kafka is often the most expensive part. To leave it out, set:

```text
OUTBOX_RELAY_ENABLED=false
KAFKA_CONSUMER_ENABLED=false
```

Payments, refunds and the ledger work normally. Events collect in `outbox_events` and are published if you enable the relay later.

For hosted Kafka with a login, set `SPRING_KAFKA_PROPERTIES_SECURITY_PROTOCOL`, `SPRING_KAFKA_PROPERTIES_SASL_MECHANISM` and `SPRING_KAFKA_PROPERTIES_SASL_JAAS_CONFIG`.

## When something goes wrong

| Symptom | Check |
|---|---|
| Stops with `Could not resolve placeholder` | That variable is missing |
| `Schema-validation` or Flyway error at startup | Someone changed the database or an applied migration; never edit an applied migration |
| `payflow_outbox_pending` keeps growing | Kafka is unreachable; events send themselves once it is back |
| `payflow_outbox_failed` above 0 | Fix the cause, then `POST /api/v1/admin/outbox/requeue-failed` as admin |
| `payflow_refunds_pending` above 0 for long | The gateway is failing; recovery retries every minute for 23 hours |
| Reconciliation shows `STALE_PENDING_REFUND` | Look up the refund at the gateway by refund ID and resolve it by hand |
