package com.example.smsgateway.service;

import com.example.smsgateway.config.RabbitConfig;
import com.example.smsgateway.domain.SmsMessage;
import com.example.smsgateway.domain.SmsMessageRepository;
import com.example.smsgateway.queue.SubmitPublisher;
import com.example.smsgateway.queue.SubmitSmsCommand;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.springframework.amqp.AmqpException;
import org.springframework.stereotype.Service;

@Service
public class SmsService {

    private final SmsMessageRepository repository;
    private final SubmitPublisher publisher;

    public SmsService(SmsMessageRepository repository, SubmitPublisher publisher) {
        this.repository = repository;
        this.publisher = publisher;
    }

    /**
     * Queues the message on {@code sms.submit} and returns once the broker has confirmed it.
     * Dedupe on requestId is best effort: only requests that were already submitted and recorded
     * are rejected; the listener skips any later duplicate that is already recorded.
     *
     * @throws DuplicateRequestException if a message with this requestId is already recorded
     * @throws AmqpException if the broker did not confirm the publish
     */
    public SubmitSmsCommand accept(String requestId, String msisdn, String senderName, String message) {
        String normalizedMsisdn = msisdn.startsWith("+") ? msisdn.substring(1) : msisdn;
        repository.findByRequestId(requestId).ifPresent(existing -> {
            throw new DuplicateRequestException(existing);
        });
        SubmitSmsCommand command = new SubmitSmsCommand(requestId, normalizedMsisdn, senderName, message,
                Instant.now());
        publisher.publish(RabbitConfig.SUBMIT_QUEUE, command, Map.of(RabbitConfig.ATTEMPT_HEADER, 1));
        return command;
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
