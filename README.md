# Webhook Relay

Webhook Relay is a general-purpose, config-driven HMAC webhook relay backed by a PostgreSQL transactional inbox/outbox. It validates provider signatures, records each event once, and fans it out to configured HTTP targets in the same transaction; Stripe and GitHub are example provider configurations.

## How it works

```text
Webhook → configured HMAC verification → inbox_events (unique provider + event ID)
                                      └→ outbox_events (one row per target)
                                                ↓
                                      OutboxRelayWorker
                                      FOR UPDATE SKIP LOCKED
                                      HTTP POST → PUBLISHED
                                           failure → retry → DEAD
                                                          ↓
                                              list or replay via API
```

The ingestion endpoint validates the signature against the raw request body and checks that the body is valid JSON. A duplicate `(provider, event ID)` is accepted but does not create another inbox row or fan-out. The scheduled worker claims batches with `FOR UPDATE SKIP LOCKED` and a lease, sends each payload as JSON, and retries failed deliveries with capped exponential backoff and jitter. After the configured maximum attempts, an event is marked `DEAD`.

## Key design choices

- The PostgreSQL outbox keeps accepted events and their delivery work in the same transaction. This service does not require Kafka for its current fan-out flow.
- Delivery is at least once: a target can receive a request again if a delivery succeeds but the worker cannot record it as published. Targets should handle duplicate event IDs safely.
- Admin endpoints require `X-Admin-Api-Key`. The configured and supplied keys are compared with `MessageDigest.isEqual`.
- Logs use SLF4J MDC fields `provider`, `eventId`, and `outboxId` to associate intake and delivery messages.
- The dead-event API uses `page` and `size` parameters and returns total counts, avoiding an unbounded response as the dead-letter list grows.

## Known limitations / What I’d add next

- A circuit breaker per target.
- A 30-day retention and purge job.
- Connection and worker isolation for slow targets.
- An optional UI for inspecting and replaying events.

## Local setup

Copy `.env.example` to `.env`, set `RELAY_ADMIN_API_KEY`, `STRIPE_SECRET`, and `GITHUB_SECRET`, then start PostgreSQL:

```sh
cp .env.example .env
docker compose up -d
```

The `.env` file also defines `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, and `DB_PASSWORD`. The Compose service uses those values to configure PostgreSQL. Spring imports `.env` and Flyway applies the migrations at startup.

Run the application and the verification suite with Java 21:

```sh
./mvnw spring-boot:run
./mvnw verify
```

Provider targets, signature algorithms, encodings, prefixes, and worker settings are in `src/main/resources/application.yaml`. Add a provider under `relay.providers` without changing application code by setting its event ID header, signature header, secret (which can reference its own environment variable), target URL list, and optional signature settings. Supported algorithms are `HMAC_SHA256` and `HMAC_SHA512`; supported encodings are `HEX`, `BASE64`, and `BASE64_URL`. An empty `signature-prefix` requires an unprefixed signature; a non-empty value must exactly prefix the supplied signature. The checked-in Stripe and GitHub target URLs are examples; change them to the endpoints that should receive deliveries.

## Quick manual test

With the application running, load the same secret values from `.env` into the shell. The signature is HMAC-SHA256 over the exact request body bytes. Stripe is configured for unprefixed HEX signatures; GitHub requires the `sha256=` prefix. A provider with a blank secret is logged at `WARN` during startup and its webhook requests receive `401`.

```sh
set -a
. ./.env
set +a

body='{"id":"evt_manual_001","type":"invoice.paid"}'
signature=$(printf '%s' "$body" | openssl dgst -sha256 -hmac "$STRIPE_SECRET" -hex | awk '{print $NF}')

curl -i -X POST http://localhost:8080/api/v1/webhooks/stripe \
  -H 'Content-Type: application/json' \
  -H 'X-Event-Id: evt_manual_001' \
  -H "X-Webhook-Signature: $signature" \
  --data "$body"
```

The request returns `202 Accepted`. Stripe is configured with `X-Event-Id` and `X-Webhook-Signature`; GitHub uses `X-GitHub-Delivery` and `X-Hub-Signature-256`.

List dead events with optional zero-based pagination (defaults: `page=0`, `size=10`). Replay requires an event whose status is `DEAD`; the webhook above may not produce one if its configured targets succeed. This example takes the first dead event ID from the response with `jq` and replays it:

```sh
set -a
. ./.env
set +a

dead_events=$(curl -fsS 'http://localhost:8080/api/v1/outbox/dead?page=0&size=10' \
  -H "X-Admin-Api-Key: $RELAY_ADMIN_API_KEY"
)
printf '%s\n' "$dead_events" | jq .
OUTBOX_ID=$(printf '%s' "$dead_events" | jq -r '.content[0].id')

curl -i -X POST "http://localhost:8080/api/v1/outbox/$OUTBOX_ID/replay" \
  -H "X-Admin-Api-Key: $RELAY_ADMIN_API_KEY"
```

Replay resets the selected `DEAD` event to `PENDING` and clears its previous attempt count and error. It returns `202 Accepted` when the event was replayed and `404 Not Found` if the ID is not currently a dead event.
