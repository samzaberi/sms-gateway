package com.example.smsgateway.service;

import com.example.smsgateway.config.SmppProperties;
import com.example.smsgateway.domain.SmsMessage;
import com.example.smsgateway.smpp.MessageIdNormalizer;
import com.example.smsgateway.smpp.TransmitterSession;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.jsmpp.InvalidResponseException;
import org.jsmpp.PDUException;
import org.jsmpp.SMPPConstant;
import org.jsmpp.extra.NegativeResponseException;
import org.jsmpp.extra.ResponseTimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Polls PENDING messages from the database and submits them over the TX bind.
 * Submits run on virtual threads, throttled to {@code smpp.submit-tps}.
 */
@Component
public class SubmitWorker {

    private static final Logger log = LoggerFactory.getLogger(SubmitWorker.class);
    private static final Duration MAX_RETRY_DELAY = Duration.ofMinutes(10);

    /** SMSC responses worth retrying later. */
    private static final Set<Integer> TRANSIENT_STATUSES = Set.of(
            SMPPConstant.STAT_ESME_RTHROTTLED,
            SMPPConstant.STAT_ESME_RMSGQFUL,
            SMPPConstant.STAT_ESME_RSYSERR,
            SMPPConstant.STAT_ESME_RINVBNDSTS);

    private final TransmitterSession transmitter;
    private final SubmitStateService state;
    private final DlrService dlrService;
    private final MessageIdNormalizer normalizer;
    private final SmppProperties properties;
    private final RateLimiter rateLimiter;

    public SubmitWorker(TransmitterSession transmitter, SubmitStateService state, DlrService dlrService,
                        MessageIdNormalizer normalizer, SmppProperties properties) {
        this.transmitter = transmitter;
        this.state = state;
        this.dlrService = dlrService;
        this.normalizer = normalizer;
        this.properties = properties;
        this.rateLimiter = new RateLimiter(properties.submitTps());
    }

    @Scheduled(fixedDelayString = "${smpp.worker.poll-interval:500ms}")
    public void poll() {
        if (!transmitter.isBound()) {
            return;
        }
        List<SmsMessage> batch = state.claimBatch(properties.worker().batchSize());
        if (batch.isEmpty()) {
            return;
        }
        log.debug("Submitting batch of {}", batch.size());
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            batch.forEach(m -> executor.submit(() -> submit(m)));
        } // close() waits for the whole batch
    }

    /** Rows left in SUBMITTING (e.g. crash mid-submit) are flagged, not resent, to avoid duplicates. */
    @Scheduled(fixedDelayString = "60s", initialDelayString = "60s")
    public void reapStuckSubmissions() {
        Instant cutoff = Instant.now().minus(properties.worker().stuckSubmittingTimeout());
        int n = state.markStuckAsUnknown(cutoff);
        if (n > 0) {
            log.warn("Marked {} message(s) stuck in SUBMITTING as SUBMIT_UNKNOWN", n);
        }
    }

    void submit(SmsMessage m) {
        String rawId;
        try {
            rateLimiter.acquire();
            rawId = transmitter.submit(m.getSenderName(), m.getMsisdn(), m.getMessage());
        } catch (NegativeResponseException e) {
            int status = e.getCommandStatus();
            String code = "SMPP_0x%08X".formatted(status);
            if (TRANSIENT_STATUSES.contains(status)) {
                retryOrFail(m, code);
            } else {
                log.warn("requestId={} rejected by SMSC: {}", m.getRequestId(), code);
                state.markFailed(m.getId(), code);
            }
            return;
        } catch (ResponseTimeoutException e) {
            // The SMSC may or may not have accepted it; retrying favours delivery over duplicates.
            retryOrFail(m, "SUBMIT_TIMEOUT");
            return;
        } catch (TransmitterSession.NotBoundException e) {
            retryOrFail(m, "NOT_BOUND");
            return;
        } catch (IOException e) {
            retryOrFail(m, "IO_ERROR");
            return;
        } catch (PDUException | InvalidResponseException e) {
            log.warn("requestId={} invalid PDU/response: {}", m.getRequestId(), e.getMessage());
            state.markFailed(m.getId(), e instanceof PDUException ? "INVALID_PDU" : "INVALID_RESPONSE");
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            retryOrFail(m, "INTERRUPTED");
            return;
        }

        // The SMSC accepted the message; from here on never resubmit it.
        String messageId = normalizer.fromSubmitResponse(rawId);
        try {
            if (state.markSubmitted(m.getId(), messageId)) {
                log.info("Submitted requestId={} messageId={}", m.getRequestId(), messageId);
                dlrService.reconcile(messageId);
            } else {
                log.warn("requestId={} messageId={} submitted but row no longer SUBMITTING", m.getRequestId(), messageId);
            }
        } catch (RuntimeException e) {
            log.error("requestId={} submitted with messageId={} but recording it failed; row will become SUBMIT_UNKNOWN",
                    m.getRequestId(), messageId, e);
        }
    }

    private void retryOrFail(SmsMessage m, String code) {
        int attempts = m.getAttempts(); // already incremented when claimed
        if (attempts >= properties.worker().maxAttempts()) {
            log.warn("requestId={} failed after {} attempts: {}", m.getRequestId(), attempts, code);
            state.markFailed(m.getId(), code);
            return;
        }
        Duration delay = properties.worker().retryBaseDelay().multipliedBy(1L << Math.min(attempts - 1, 16));
        if (delay.compareTo(MAX_RETRY_DELAY) > 0) {
            delay = MAX_RETRY_DELAY;
        }
        log.info("requestId={} attempt {} failed ({}), retrying in {}", m.getRequestId(), attempts, code, delay);
        state.markForRetry(m.getId(), Instant.now().plus(delay), code);
    }
}
