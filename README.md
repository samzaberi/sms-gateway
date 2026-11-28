# SMS Gateway

Spring Boot 4 / Java 25 service that accepts SMS requests over REST and sends them to an SMSC over SMPP
using [jsmpp](https://jsmpp.org/). Delivery reports come back on a separate receiver bind and update each
message's status in Postgres.

## How it works

- **TX bind** (`smpp.tx.*`) sends `submit_sm`.
- **RX bind** (`smpp.rx.*`, different system id) receives `deliver_sm` delivery receipts.
- `POST /api/v1/sms` stores the request as `PENDING` and returns `202 Accepted`.
- A background worker submits pending messages, throttled to `smpp.submit-tps`, and stores the SMSC
  `message_id` next to the `request_id` (status `SUBMITTED`).
- Each delivery receipt is matched to a message by `message_id`, and the status changes to `DELIVERED`,
  `UNDELIVERABLE`, `EXPIRED`, `REJECTED`, and so on.
- Long messages are sent in one `submit_sm` using the `message_payload` TLV. Text that fits the GSM-7
  alphabet is sent as GSM-7; anything else is sent as UCS2.

### Message statuses

| Status | Meaning |
|---|---|
| `PENDING` | Queued, waiting to be submitted (or waiting to be retried) |
| `SUBMITTING` | Being sent to the SMSC right now |
| `SUBMITTED` | Accepted by the SMSC; waiting for a delivery receipt |
| `FAILED` | Rejected by the SMSC, or the retries ran out (see `errorCode`) |
| `SUBMIT_UNKNOWN` | The service stopped mid-submit, so the outcome is unknown. It is not resent automatically |
| `DELIVERED`, `UNDELIVERABLE`, `EXPIRED`, `DELETED`, `REJECTED`, `ACCEPTED`, `ENROUTE`, `UNKNOWN` | From the delivery receipt |

## Prerequisites

- Java 25
- Maven 3.8+
- Docker (for the local database and for the integration tests)

## Setup

### 1. Start a test database

With Docker Compose (uses `compose.yaml`):

```bash
docker compose up -d
```

Or with plain Docker:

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
| `SMPP_HOST` / `SMPP_PORT` | `localhost` / `2775` | SMSC address |
| `SMPP_TX_SYSTEM_ID` / `SMPP_TX_PASSWORD` | `tx_user` / `tx_pass` | Transmitter bind credentials |
| `SMPP_RX_SYSTEM_ID` / `SMPP_RX_PASSWORD` | `rx_user` / `rx_pass` | Receiver bind credentials |
| `SMPP_TX_SYSTEM_TYPE` / `SMPP_RX_SYSTEM_TYPE` | empty | Optional system_type |
| `SMPP_DLR_ID_FORMAT` | `AS_IS` | `AS_IS`, `SUBMIT_HEX_DLR_DECIMAL` or `SUBMIT_DECIMAL_DLR_HEX`. Use the last two if your SMSC returns the id in a different radix in `submit_sm_resp` and in the DLR |

Other settings under `smpp:` in `application.yml` include `submit-tps`, the `worker.*` settings (batch
size, max attempts, retry delay) and the reconnect and enquire-link intervals.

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

Responses: `202` queued · `400` validation errors · `409` duplicate `requestId` (the body includes the
existing record).

### Check status

```bash
curl localhost:8080/api/v1/sms/r1
```

### Health

```bash
curl localhost:8080/actuator/health
```

The `smpp` component is `UP` only when both the TX and RX binds are bound.

## Tests

```bash
mvn verify
```

The integration tests start Postgres with Testcontainers (Docker must be running) and use an in-process
jsmpp SMSC simulator (`src/test/java/.../support/SmscSimulator.java`). No external SMSC or database is
needed.
