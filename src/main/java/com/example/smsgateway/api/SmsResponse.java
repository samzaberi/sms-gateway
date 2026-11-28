package com.example.smsgateway.api;

import com.example.smsgateway.domain.MessageStatus;
import com.example.smsgateway.domain.SmsMessage;
import java.time.Instant;

public record SmsResponse(
        String requestId,
        String msisdn,
        String senderName,
        MessageStatus status,
        String messageId,
        String errorCode,
        int attempts,
        Instant createdAt,
        Instant submittedAt,
        Instant dlrReceivedAt) {

    public static SmsResponse from(SmsMessage m) {
        return new SmsResponse(m.getRequestId(), m.getMsisdn(), m.getSenderName(), m.getStatus(), m.getMessageId(),
                m.getErrorCode(), m.getAttempts(), m.getCreatedAt(), m.getSubmittedAt(), m.getDlrReceivedAt());
    }
}
