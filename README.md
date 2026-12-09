# SMS Gateway

Spring Boot 4 / Java 25 service that accepts SMS requests over REST and sends them to an SMSC over SMPP
using [jsmpp](https://jsmpp.org/). Requests are queued in RabbitMQ; delivery reports come back on a
separate receiver bind and update each message's status in Postgres.

## How it works

- **TX bind** (`smpp.tx.*`) sends `submit_sm`.
- **RX bind** (`smpp.rx.*`, different system id) receives `deliver_sm` delivery receipts.
- `POST /api/v1/sms` publishes the request to the `sms.submit` queue and returns `202 Accepted`
  (status `QUEUED`) once RabbitMQ has confirmed it. If the broker can't take it, the response is `503`.
- A listener consumes `sms.submit`, throttled to `smpp.submit-tps`. It runs only while the TX bind is up,
  so during an SMSC outage messages wait on the queue instead of using up retries.
- A database row is written **only after the SMSC accepts the message**. It holds the request, the SMSC
  `message_id` and the status `SUBMITTED`. Until then, `GET` returns `404`.
- Each delivery receipt is matched to a message by `message_id`, and the status changes to `DELIVERED`,
  `UNDELIVERABLE`, `EXPIRED`, `REJECTED`, and so on. A receipt that arrives before the row is written is
  parked and applied once the row exists.
- Long messages are sent in one `submit_sm` using the `message_payload` TLV. Text that fits the GSM-7
  alphabet is sent as GSM-7; anything else is sent as UCS2.

### Queues

All queues are durable and use the default exchange (routing key = queue name). They are declared on
startup.

| Queue | Purpose |
|---|---|
| `sms.submit` | Messages waiting to be submitted |
| `sms.submit.retry` | Transient failures (throttling, SMSC queue full, timeouts, bind lost). Messages wait `sms.queue.retry-delay` (queue TTL), then go back to `sms.submit` with `x-attempt` incremented |
| `sms.submit.dlq` | Permanent SMSC rejections, and messages that ran out of `sms.queue.max-attempts`. Headers: `x-error-code`, `x-attempts`. Nothing consumes it: inspect or move messages by hand |
| `sms.submit.unrecorded` | The SMSC accepted the message but the database write failed. Header `x-message-id` holds the SMSC id so the row can be inserted by hand. These are never resubmitted |

`requestId` dedupe is best effort: a POST gets `409` only if the request is already recorded, and the
listener skips a message whose `requestId` is already recorded. Two identical POSTs sent before the
first one is submitted can both reach the SMSC. Delivery from the queue is at-least-once.

### Message statuses

| Status | Meaning |
|---|---|
| `QUEUED` | Only in the `POST` response: the request is on the queue. `GET` returns `404` at this stage |
| `SUBMITTED` | Accepted by the SMSC; waiting for a delivery receipt |
| `DELIVERED`, `UNDELIVERABLE`, `EXPIRED`, `DELETED`, `REJECTED`, `ACCEPTED`, `ENROUTE`, `UNKNOWN` | From the delivery receipt |

Messages that fail to submit never get a row; they end up in `sms.submit.dlq`.

## Prerequisites

- Java 25
- Maven 3.8+
- Docker (for the local database and broker, and for the integration tests)

## Setup

### 1. Start Postgres and RabbitMQ

With Docker Compose (uses `compose.yaml`):

```bash
docker compose up -d
```

This starts Postgres on `5432` and RabbitMQ on `5672`, with the management UI at
<http://localhost:15672> (`guest` / `guest`).

Or start the database with plain Docker (you also need a RabbitMQ broker):

```bash
docker run -d --name sms-gateway-db \
  -e POSTGRES_DB=smsgateway \
  -e POSTGRES_USER=smsgateway \
  -e POSTGRES_PASSWORD=smsgateway \
  -p 5432:5432 \
  postgres:17
```

Flyway creates the schema when the application starts. To connect to the database:

```bash
docker exec -it sms-gateway-db psql -U smsgateway -d smsgateway
```

(With Compose, use `docker compose exec postgres psql -U smsgateway -d smsgateway`.)

To stop it and delete its data:

```bash
docker rm -f sms-gateway-db      # or: docker compose down -v
```

### 2. Configure the SMSC

Every setting has a default in `src/main/resources/application.yml` and can be overridden with an
environment variable:

| Variable | Default | Description |
|---|---|---|
| `DB_URL` | `jdbc:postgresql://localhost:5432/smsgateway` | JDBC URL |
| `DB_USERNAME` / `DB_PASSWORD` | `smsgateway` / `smsgateway` | DB credentials |
| `RABBITMQ_HOST` / `RABBITMQ_PORT` | `localhost` / `5672` | RabbitMQ address |
| `RABBITMQ_USERNAME` / `RABBITMQ_PASSWORD` | `guest` / `guest` | RabbitMQ credentials |
| `SMPP_HOST` / `SMPP_PORT` | `localhost` / `2775` | SMSC address |
| `SMPP_TX_SYSTEM_ID` / `SMPP_TX_PASSWORD` | `tx_user` / `tx_pass` | Transmitter bind credentials |
| `SMPP_RX_SYSTEM_ID` / `SMPP_RX_PASSWORD` | `rx_user` / `rx_pass` | Receiver bind credentials |
| `SMPP_TX_SYSTEM_TYPE` / `SMPP_RX_SYSTEM_TYPE` | empty | Optional system_type |
| `SMPP_DLR_ID_FORMAT` | `AS_IS` | `AS_IS`, `SUBMIT_HEX_DLR_DECIMAL` or `SUBMIT_DECIMAL_DLR_HEX`. Use the last two if your SMSC returns the id in a different radix in `submit_sm_resp` and in the DLR |

Other settings under `smpp:` in `application.yml` include `submit-tps` and the reconnect and
enquire-link intervals. The queue settings are under `sms.queue`:

| Setting | Default | Description |
|---|---|---|
| `retry-delay` | `10s` | Delay before a transient failure is retried. It is the TTL of `sms.submit.retry`, so after changing it, delete that queue and let the service declare it again |
| `max-attempts` | `5` | Total submit attempts before a message goes to `sms.submit.dlq` |
| `publish-confirm-timeout` | `5s` | How long `POST` waits for the broker to confirm the publish |

Listener concurrency and prefetch are under `spring.rabbitmq.listener.simple`.

### 3. Run

```bash
SMPP_HOST=smsc.example.com SMPP_PORT=2775 \
SMPP_TX_SYSTEM_ID=mytx SMPP_TX_PASSWORD=secret \
SMPP_RX_SYSTEM_ID=myrx SMPP_RX_PASSWORD=secret \
mvn spring-boot:run
```

Or build a jar:

```bash
mvn clean package
java -jar target/sms-gateway-0.0.1-SNAPSHOT.jar
```

## API

### Send an SMS

```bash
curl -X POST localhost:8080/api/v1/sms \
  -H 'Content-Type: application/json' \
  -d '{"requestId":"r1","msisdn":"254700000000","message":"hello","senderName":"ACME"}'
```

| Field | Rules |
|---|---|
| `requestId` | Required, max 64 chars, unique (idempotency key) |
| `msisdn` | International format, optional leading `+` (E.164) |
| `message` | Required, max 1600 chars |
| `senderName` | Up to 11 alphanumeric chars, or up to 15 digits |

Responses: `202` queued (`{"requestId":"r1","status":"QUEUED"}`) · `400` validation errors ·
`409` `requestId` already submitted (the body includes the existing record) · `503` the queue is
unavailable, so the message was not accepted and can be retried.

### Check status

```bash
curl localhost:8080/api/v1/sms/r1
```

Returns `404` until the SMSC has accepted the message, then the stored record.

### Health

```bash
curl localhost:8080/actuator/health
```

The `smpp` component is `UP` only when both the TX and RX binds are bound. The `rabbit` component shows
the broker connection.

## Tests

```bash
mvn verify
```

The integration tests start Postgres and RabbitMQ with Testcontainers (Docker must be running) and use
an in-process jsmpp SMSC simulator (`src/test/java/.../support/SmscSimulator.java`). No external SMSC,
database or broker is needed.
