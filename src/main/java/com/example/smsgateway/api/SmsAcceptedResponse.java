package com.example.smsgateway.api;

/**
 * Returned by POST once the request is safely on the queue. There is no stored record yet:
 * GET returns 404 until the SMSC has accepted the message.
 */
public record SmsAcceptedResponse(String requestId, String status) {

    public static final String QUEUED = "QUEUED";

    public static SmsAcceptedResponse queued(String requestId) {
        return new SmsAcceptedResponse(requestId, QUEUED);
    }
}
