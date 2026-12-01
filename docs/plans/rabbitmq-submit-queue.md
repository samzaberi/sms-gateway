# Plan: Queue SMS submits through RabbitMQ

## Context
Today `POST /api/v1/sms` inserts a `PENDING` row, and `SubmitWorker` polls Postgres (`FOR UPDATE SKIP LOCKED`), submits over the TX bind and moves the row through `SUBMITTING → SUBMITTED / PENDING(retry) / FAILED / SUBMIT_UNKNOWN`.

The new design:
- The API publishes the request to RabbitMQ.
- A consumer submits it over SMPP.
- A DB row is written **only after a successful submit**. It holds the request details, the SMSC `message_id` and the status `SUBMITTED`.
- Failed submits are requeued.
- The RX bind (`ReceiverSession` → `DlrService`) stays as it is and keeps updating the row's status from delivery reports.

Decisions you made:
- **Delayed retry + DLQ.** Transient failures retry after a delay through a TTL retry queue. After `max-attempts`, and for permanent SMSC rejections, the message goes to the DLQ.
- **Best-effort dedupe.** POST returns 409 only if `requestId` is already in the DB, and the consumer skips a `requestId` that is already recorded. GET returns 404 until the submit succeeds.

## Step 0
Save this plan in the project as `docs/plans/rabbitmq-submit-queue.md`, before any code changes.

## RabbitMQ topology (declared as Spring beans)
- `sms.submit` is a durable queue that the consumer listens on.
- `sms.submit.retry` is a durable queue with `x-message-ttl = sms.queue.retry-delay` (default 10s) and `x-dead-letter-exchange=""`, `x-dead-letter-routing-key=sms.submit`. Expired messages flow back to the main queue. A fixed TTL per queue avoids the head-of-line problem that per-message TTLs have.
- `sms.submit.dlq` is a durable queue that holds messages that failed permanently or ran out of retries. Headers record the reason: `x-error-code`, `x-attempts`.
- `sms.submit.unrecorded` is a durable queue for messages the SMSC accepted but whose DB write failed. It carries `messageId` so the row can be replayed by hand, and the message is never resubmitted.
- Everything goes through the default exchange with routing key = queue name, so no extra exchanges are needed.

## Changes

### Build / config
- `pom.xml`: add `spring-boot-starter-amqp`. For tests, add `testcontainers-rabbitmq` (and `spring-rabbit-test` if needed).
- `compose.yaml`: add a `rabbitmq:4-management` service on ports 5672 and 15672.
- `application.yml`:
  - `spring.rabbitmq.*` with env overrides (`RABBITMQ_HOST/PORT/USERNAME/PASSWORD`) and `publisher-confirm-type: simple`.
  - Listener settings: `acknowledge-mode: auto`, `prefetch`, and `concurrency` / `max-concurrency` (≈ submit-tps-bound).
  - A new `sms.queue.*` block: `retry-delay`, `max-attempts`. Remove `smpp.worker.*` (poll-interval, batch-size, stuck-submitting-timeout), because the DB poller goes away.
- `config/SmppProperties.java`: drop `Worker`. Add a `QueueProperties` record (`@ConfigurationProperties("sms.queue")`) with `retryDelay`, `maxAttempts`, `publishConfirmTimeout`.
- New `config/RabbitConfig.java`: declares the queues, a JSON message converter (Spring AMQP 4's Jackson 3 converter), and a `RabbitTemplate` that uses it.

### Message
- New `queue/SubmitSmsCommand` record: `requestId, msisdn (normalized), senderName, message, acceptedAt`. The attempt count travels in the `x-attempt` header, not in the body.

### API path (`service/SmsService.java`, `api/SmsController.java`)
- `accept(...)` normalizes the msisdn as it does today.
  - If `repository.findByRequestId` finds a row, it throws `DuplicateRequestException` (409, unchanged).
  - Otherwise it publishes `SubmitSmsCommand` to `sms.submit` via `rabbitTemplate.invoke(ops -> { ops.convertAndSend(...); ops.waitForConfirmsOrDie(timeout); })`, so the 202 is sent only after the broker confirms. The message is persistent.
- POST returns `202` with a new `SmsAcceptedResponse(requestId, status="QUEUED")`, because there is no entity yet. `SmsResponse` is still used by GET and in the 409 body.
- `ApiExceptionHandler`: map `AmqpException` (publish or confirm failure) → `503 Service Unavailable`.

### Consumer: replaces `SubmitWorker`
New `service/SubmitListener.java` with `@RabbitListener(queues = "sms.submit", id = "smsSubmit")`, taking `SubmitSmsCommand` and `@Header("x-attempt")`. The steps:
1. If `repository.existsByRequestId(requestId)`, log it and return (ack). This is the dedupe.
2. `rateLimiter.acquire()` (reuse `service/RateLimiter.java`), then `transmitter.submit(...)`.
3. Classify errors with the existing `TRANSIENT_STATUSES` and exception mapping from `SubmitWorker.submit`:
   - Transient (`TRANSIENT_STATUSES`, timeout, `NotBoundException`, `IOException`, interrupted):
     - if `attempt < maxAttempts`, publish to `sms.submit.retry` with `x-attempt+1` and `x-error-code`;
     - otherwise publish to `sms.submit.dlq`.
     - Return normally so the original is acked.
   - Permanent (other negative responses, `PDUException`, `InvalidResponseException`): publish to `sms.submit.dlq` with the error code.
   - If the republish itself throws, let the exception escape so Spring nacks and requeues. Delivery is at-least-once.
4. On success, normalize the id with `MessageIdNormalizer.fromSubmitResponse` and call `SubmitRecorder.recordSubmitted(cmd, messageId)`, which inserts the row as `SUBMITTED` with `submittedAt` and `createdAt=acceptedAt`. Then call `dlrService.reconcile(messageId)`. This keeps the existing early-DLR parking in `unmatched_dlr`.
   - If the insert fails, **never requeue**, because the SMSC already accepted the message. Retry the insert a few times with a short backoff. If it still fails, publish to `sms.submit.unrecorded` and log an error.
   - On a `request_id` unique violation (a concurrent duplicate), log a warning. The message was sent twice, which is the known limitation of best-effort dedupe.
- Pause consumption while TX is unbound so retries aren't burned during SMSC outages. Add a small scheduled `SubmitListenerControl` that checks `transmitter.isBound()` every second and calls `RabbitListenerEndpointRegistry.getListenerContainer("smsSubmit").start()/stop()`. The listener is `autoStartup=false`.

### Remove the DB-queue machinery
- Delete `service/SubmitWorker.java` and `service/SubmitStateService.java`. Replace the latter with a small `@Transactional` `SubmitRecorder` (one insert method).
- `domain/SmsMessageRepository.java`:
  - Remove `lockDuePendingIds`, `markSubmitting`, `markSubmitted`, `markForRetry`, `markFailed` and `markStuckSubmittingAsUnknown`.
  - Keep `findByRequestId` and `applyDeliveryReceipt`, and add `existsByRequestId`.
- `domain/SmsMessage.java`: drop `attempts` and `nextAttemptAt`. Change the constructor to `(requestId, msisdn, senderName, message, messageId, acceptedAt)`, setting `status=SUBMITTED` and `submittedAt=now`.
- `domain/MessageStatus.java`: remove `PENDING`, `SUBMITTING`, `FAILED` and `SUBMIT_UNKNOWN`. These states now live only in the queue and the DLQ.
- `api/SmsResponse.java`: drop `attempts`.
- New migration `db/migration/V2__queue_based_submit.sql`:
  - drop `ix_sms_message_pending`, `attempts` and `next_attempt_at`;
  - make `message_id` and `submitted_at` `not null`;
  - delete any leftover non-submitted rows first.

### Unchanged
`ReceiverSession`, `DeliveryReceiptParser`, `DlrService` (still used for DLRs and `reconcile`), `MessageEncoder`, `MessageIdNormalizer`, `TransmitterSession` and `SmppHealthIndicator`. Boot's Rabbit health indicator is added automatically.

### Docs
README: update the "How it works" flow, the status table (from `QUEUED` in the response through to the DLR states), the env vars, the compose setup and the queue and DLQ descriptions.

## Tests
- `SmsGatewayIntegrationTest`:
  - add a `@Container @ServiceConnection RabbitMQContainer("rabbitmq:4-management-alpine")`;
  - POST now expects `status=QUEUED`;
  - existing DLR / unicode / early-DLR tests keep awaiting DB status.
  - New tests:
    - **Retry then succeed.** Have the simulator return `ESME_RTHROTTLED` for the first N submits, use a short `retry-delay`, and assert the message ends `SUBMITTED`/`DELIVERED` with exactly one row.
    - **Permanent reject.** Simulator returns e.g. `ESME_RINVDSTADR`. Assert there is no DB row and the message is on `sms.submit.dlq` (read with `rabbitTemplate.receive`).
    - **Duplicate.** POST, wait for the row, then POST again → 409.
  - This needs a small hook in `support/SmscSimulator.java` to queue up submit_sm error statuses.
- `SmsControllerTest`: mock `SmsService` to return the accepted response, and add a test for 503 when publish fails.

## Verification
1. `mvn verify`. Docker is required, and Testcontainers starts Postgres and RabbitMQ.
2. Manual check:
   - Run `docker compose up -d`, then `mvn spring-boot:run` against an SMSC simulator.
   - POST a message and confirm `202 QUEUED`.
   - Watch the queue in the RabbitMQ UI at `localhost:15672`.
   - `GET /api/v1/sms/{id}` should return 404, then `SUBMITTED`, then `DELIVERED`.
   - Stop the SMSC and confirm the listener pauses and messages stay in `sms.submit`.
   - Restart it and confirm they drain.
