package com.example.smsgateway.service;

import com.example.smsgateway.domain.SmsMessage;
import com.example.smsgateway.domain.SmsMessageRepository;
import com.example.smsgateway.queue.SubmitSmsCommand;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Writes the row for a message the SMSC has accepted. */
@Service
public class SubmitRecorder {

    private final SmsMessageRepository repository;

    public SubmitRecorder(SmsMessageRepository repository) {
        this.repository = repository;
    }

    /**
     * @throws org.springframework.dao.DataIntegrityViolationException if the requestId (or messageId)
     *         is already recorded
     */
    @Transactional
    public SmsMessage recordSubmitted(SubmitSmsCommand command, String messageId) {
        return repository.saveAndFlush(new SmsMessage(command.requestId(), command.msisdn(), command.senderName(),
                command.message(), messageId, command.acceptedAt()));
    }
}
