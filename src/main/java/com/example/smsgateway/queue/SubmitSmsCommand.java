package com.example.smsgateway.queue;

import java.time.Instant;

/**
 * Body of the messages on {@code sms.submit}. The attempt number travels in the
 * {@code x-attempt} header, so the body never changes between retries.
 *
 * @param msisdn already normalized (no leading {@code +})
 */
public record SubmitSmsCommand(String requestId, String msisdn, String senderName, String message,
                               Instant acceptedAt) {
}
