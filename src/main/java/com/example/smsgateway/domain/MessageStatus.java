package com.example.smsgateway.domain;

import org.jsmpp.util.DeliveryReceiptState;

public enum MessageStatus {
    /**
     * Accepted by the SMSC. Rows are only written after a successful submit; queued, retrying and
     * failed messages live in RabbitMQ (sms.submit, sms.submit.retry, sms.submit.dlq).
     */
    SUBMITTED,

    // Delivery receipt states
    ENROUTE,
    DELIVERED,
    EXPIRED,
    DELETED,
    UNDELIVERABLE,
    ACCEPTED,
    UNKNOWN,
    REJECTED;

    public static MessageStatus fromReceiptState(DeliveryReceiptState state) {
        if (state == null) {
            return UNKNOWN;
        }
        return switch (state) {
            case ENROUTE -> ENROUTE;
            case DELIVRD -> DELIVERED;
            case EXPIRED -> EXPIRED;
            case DELETED -> DELETED;
            case UNDELIV -> UNDELIVERABLE;
            case ACCEPTD -> ACCEPTED;
            case UNKNOWN -> UNKNOWN;
            case REJECTD -> REJECTED;
        };
    }

    /** Parses the textual "stat:" value of a DLR (e.g. DELIVRD). */
    public static MessageStatus fromReceiptStat(String stat) {
        if (stat == null) {
            return UNKNOWN;
        }
        DeliveryReceiptState state = DeliveryReceiptState.getByName(stat.trim().toUpperCase());
        return fromReceiptState(state);
    }
}
