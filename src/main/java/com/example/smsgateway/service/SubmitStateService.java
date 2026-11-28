package com.example.smsgateway.service;

import com.example.smsgateway.domain.SmsMessage;
import com.example.smsgateway.domain.SmsMessageRepository;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Short, single-purpose transactions around the submit lifecycle. */
@Service
public class SubmitStateService {

    private final SmsMessageRepository repository;

    public SubmitStateService(SmsMessageRepository repository) {
        this.repository = repository;
    }

    /** Atomically moves a batch of due PENDING messages to SUBMITTING (safe across instances). */
    @Transactional
    public List<SmsMessage> claimBatch(int limit) {
        List<Long> ids = repository.lockDuePendingIds(limit);
        if (ids.isEmpty()) {
            return List.of();
        }
        repository.markSubmitting(ids, Instant.now());
        return repository.findAllById(ids).stream().sorted(Comparator.comparing(SmsMessage::getId)).toList();
    }

    @Transactional
    public boolean markSubmitted(long id, String messageId) {
        return repository.markSubmitted(id, messageId, Instant.now()) > 0;
    }

    @Transactional
    public void markForRetry(long id, Instant nextAttemptAt, String errorCode) {
        repository.markForRetry(id, nextAttemptAt, errorCode, Instant.now());
    }

    @Transactional
    public void markFailed(long id, String errorCode) {
        repository.markFailed(id, errorCode, Instant.now());
    }

    @Transactional
    public int markStuckAsUnknown(Instant cutoff) {
        return repository.markStuckSubmittingAsUnknown(cutoff, Instant.now());
    }
}
