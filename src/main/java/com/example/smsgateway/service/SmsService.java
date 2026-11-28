package com.example.smsgateway.service;

import com.example.smsgateway.domain.SmsMessage;
import com.example.smsgateway.domain.SmsMessageRepository;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

@Service
public class SmsService {

    private final SmsMessageRepository repository;

    public SmsService(SmsMessageRepository repository) {
        this.repository = repository;
    }

    /** Queues a message as PENDING. requestId is the idempotency key. */
    public SmsMessage accept(String requestId, String msisdn, String senderName, String message) {
        repository.findByRequestId(requestId).ifPresent(existing -> {
            throw new DuplicateRequestException(existing);
        });
        String normalizedMsisdn = msisdn.startsWith("+") ? msisdn.substring(1) : msisdn;
        try {
            return repository.saveAndFlush(new SmsMessage(requestId, normalizedMsisdn, senderName, message));
        } catch (DataIntegrityViolationException e) {
            // concurrent request with the same requestId
            throw repository.findByRequestId(requestId).map(DuplicateRequestException::new).orElseThrow(() -> e);
        }
    }

    public Optional<SmsMessage> find(String requestId) {
        return repository.findByRequestId(requestId);
    }

    public static class DuplicateRequestException extends RuntimeException {
        private final transient SmsMessage existing;

        public DuplicateRequestException(SmsMessage existing) {
            super("Duplicate requestId " + existing.getRequestId());
            this.existing = existing;
        }

        public SmsMessage existing() {
            return existing;
        }
    }
}
