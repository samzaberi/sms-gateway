package com.example.smsgateway.domain;

import org.jsmpp.util.DeliveryReceiptState;

public enum MessageStatus {
    // Submission lifecycle
    PENDING,
    SUBMITTING,
    SUBMITTED,
    FAILED,
    /** Process stopped mid-submit; outcome unknown, not retried to avoid duplicates. */
    SUBMIT_UNKNOWN,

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
