package com.example.smsgateway.service;

import static com.example.smsgateway.config.RabbitConfig.ATTEMPTS_HEADER;
import static com.example.smsgateway.config.RabbitConfig.ATTEMPT_HEADER;
import static com.example.smsgateway.config.RabbitConfig.DLQ;
import static com.example.smsgateway.config.RabbitConfig.ERROR_CODE_HEADER;
import static com.example.smsgateway.config.RabbitConfig.MESSAGE_ID_HEADER;
import static com.example.smsgateway.config.RabbitConfig.RETRY_QUEUE;
import static com.example.smsgateway.config.RabbitConfig.UNRECORDED_QUEUE;

import com.example.smsgateway.config.QueueProperties;
import com.example.smsgateway.config.RabbitConfig;
import com.example.smsgateway.config.SmppProperties;
import com.example.smsgateway.domain.SmsMessageRepository;
import com.example.smsgateway.queue.SubmitPublisher;
import com.example.smsgateway.queue.SubmitSmsCommand;
import com.example.smsgateway.smpp.MessageIdNormalizer;
import com.example.smsgateway.smpp.TransmitterSession;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.jsmpp.InvalidResponseException;
import org.jsmpp.PDUException;
import org.jsmpp.SMPPConstant;
import org.jsmpp.extra.NegativeResponseException;
import org.jsmpp.extra.ResponseTimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

/**
 * Consumes {@code sms.submit} and submits each message over the TX bind, throttled to
 * {@code smpp.submit-tps}. A row is written only after the SMSC accepts the message.
 *
 * <p>Failures never throw out of the listener (so the original is acked) unless republishing to
 * the retry queue or DLQ fails; then the exception escapes, Spring nacks and the broker redelivers.
 * Delivery is therefore at-least-once.
 *
 * <p>The container is started and stopped by {@link SubmitListenerControl} as the TX bind comes and goes.
 */
@Component
public class SubmitListener {

    public static final String LISTENER_ID = "smsSubmit";

    private static final Logger log = LoggerFactory.getLogger(SubmitListener.class);

    /** SMSC responses worth retrying later. */
    static final Set<Integer> TRANSIENT_STATUSES = Set.of(
            SMPPConstant.STAT_ESME_RTHROTTLED,
            SMPPConstant.STAT_ESME_RMSGQFUL,
            SMPPConstant.STAT_ESME_RSYSERR,
            SMPPConstant.STAT_ESME_RINVBNDSTS);

    private static final int RECORD_ATTEMPTS = 3;
    private static final Duration RECORD_BACKOFF = Duration.ofMillis(200);

    private final TransmitterSession transmitter;
    private final SubmitRecorder recorder;
    private final SmsMessageRepository repository;
    private final DlrService dlrService;
    private final MessageIdNormalizer normalizer;
    private final SubmitPublisher publisher;
    private final QueueProperties queueProperties;
    private final RateLimiter rateLimiter;

    public SubmitListener(TransmitterSession transmitter, SubmitRecorder recorder, SmsMessageRepository repository,
                          DlrService dlrService, MessageIdNormalizer normalizer, SubmitPublisher publisher,
                          QueueProperties queueProperties, SmppProperties smppProperties) {
        this.transmitter = transmitter;
        this.recorder = recorder;
        this.repository = repository;
        this.dlrService = dlrService;
        this.normalizer = normalizer;
        this.publisher = publisher;
        this.queueProperties = queueProperties;
        this.rateLimiter = new RateLimiter(smppProperties.submitTps());
    }

    @RabbitListener(id = LISTENER_ID, queues = RabbitConfig.SUBMIT_QUEUE, autoStartup = "false")
    public void onSubmit(SubmitSmsCommand command,
                         @Header(name = ATTEMPT_HEADER, required = false) Integer attemptHeader) {
        int attempt = attemptHeader == null ? 1 : attemptHeader;

        // Best-effort dedupe: a redelivery or a duplicate POST of something already sent is skipped.
        if (repository.existsByRequestId(command.requestId())) {
            log.info("requestId={} already submitted, skipping duplicate", command.requestId());
            return;
        }

        String rawId;
        try {
            rateLimiter.acquire();
            rawId = transmitter.submit(command.senderName(), command.msisdn(), command.message());
        } catch (NegativeResponseException e) {
            int status = e.getCommandStatus();
            String code = "SMPP_0x%08X".formatted(status);
            if (TRANSIENT_STATUSES.contains(status)) {
                retryOrDeadLetter(command, attempt, code);
            } else {
                log.warn("requestId={} rejected by SMSC: {}", command.requestId(), code);
                deadLetter(command, attempt, code);
            }
            return;
        } catch (ResponseTimeoutException e) {
            // The SMSC may or may not have accepted it; retrying favours delivery over duplicates.
            retryOrDeadLetter(command, attempt, "SUBMIT_TIMEOUT");
            return;
        } catch (TransmitterSession.NotBoundException e) {
            retryOrDeadLetter(command, attempt, "NOT_BOUND");
            return;
        } catch (IOException e) {
            retryOrDeadLetter(command, attempt, "IO_ERROR");
            return;
        } catch (PDUException | InvalidResponseException e) {
            log.warn("requestId={} invalid PDU/response: {}", command.requestId(), e.getMessage());
            deadLetter(command, attempt, e instanceof PDUException ? "INVALID_PDU" : "INVALID_RESPONSE");
            return;
        } catch (InterruptedException e) {
            try {
                retryOrDeadLetter(command, attempt, "INTERRUPTED");
            } finally {
                Thread.currentThread().interrupt();
            }
            return;
        }

        // The SMSC accepted the message; from here on never resubmit it.
        record(command, normalizer.fromSubmitResponse(rawId), attempt);
    }

    private void retryOrDeadLetter(SubmitSmsCommand command, int attempt, String code) {
        if (attempt >= queueProperties.maxAttempts()) {
            log.warn("requestId={} failed after {} attempt(s): {}", command.requestId(), attempt, code);
            deadLetter(command, attempt, code);
            return;
        }
        log.info("requestId={} attempt {} failed ({}), retrying in {}", command.requestId(), attempt, code,
                queueProperties.retryDelay());
        publisher.publish(RETRY_QUEUE, command, Map.of(ATTEMPT_HEADER, attempt + 1, ERROR_CODE_HEADER, code));
    }

    private void deadLetter(SubmitSmsCommand command, int attempt, String code) {
        publisher.publish(DLQ, command, Map.of(ERROR_CODE_HEADER, code, ATTEMPTS_HEADER, attempt));
    }

    /** Never throws: the message is already at the SMSC, so a redelivery would send it twice. */
    private void record(SubmitSmsCommand command, String messageId, int attempt) {
        RuntimeException lastError = null;
        for (int i = 1; i <= RECORD_ATTEMPTS; i++) {
            try {
                recorder.recordSubmitted(command, messageId);
                log.info("Submitted requestId={} messageId={} (attempt {})", command.requestId(), messageId, attempt);
                reconcileParkedDlrs(messageId);
                return;
            } catch (DataIntegrityViolationException e) {
                if (alreadyRecorded(command.requestId())) {
                    // A concurrent duplicate got there first: the known limit of best-effort dedupe.
                    log.warn("requestId={} was submitted twice (this messageId={}); keeping the first record",
                            command.requestId(), messageId);
                    return;
                }
                lastError = e;
            } catch (RuntimeException e) {
                lastError = e;
            }
            if (i < RECORD_ATTEMPTS && !sleep(RECORD_BACKOFF.multipliedBy(i))) {
                break;
            }
        }

        log.error("requestId={} submitted with messageId={} but recording it failed; publishing to {}",
                command.requestId(), messageId, UNRECORDED_QUEUE, lastError);
        try {
            publisher.publish(UNRECORDED_QUEUE, command, Map.of(MESSAGE_ID_HEADER, messageId, ATTEMPTS_HEADER, attempt,
                    ERROR_CODE_HEADER, lastError == null ? "UNKNOWN" : lastError.getClass().getSimpleName()));
        } catch (RuntimeException e) {
            log.error("LOST RECORD: requestId={} msisdn={} sender={} messageId={} acceptedAt={} could not be "
                            + "published to {}", command.requestId(), command.msisdn(), command.senderName(), messageId,
                    command.acceptedAt(), UNRECORDED_QUEUE, e);
        }
    }

    private boolean alreadyRecorded(String requestId) {
        try {
            return repository.existsByRequestId(requestId);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void reconcileParkedDlrs(String messageId) {
        try {
            dlrService.reconcile(messageId);
        } catch (RuntimeException e) {
            // DlrService.reconcileUnmatched picks these up on its next run.
            log.warn("Could not apply parked DLRs for messageId={} now: {}", messageId, e.toString());
        }
    }

    private static boolean sleep(Duration d) {
        try {
            Thread.sleep(d);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
