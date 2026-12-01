package com.example.smsgateway.config;

import jakarta.validation.constraints.Min;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/** Settings for the RabbitMQ submit queue. */
@Validated
@ConfigurationProperties(prefix = "sms.queue")
public record QueueProperties(
        /* TTL of sms.submit.retry, i.e. the delay before a transient failure is retried. */
        @DefaultValue("10s") Duration retryDelay,
        /* Total submit attempts before the message is dead-lettered. */
        @DefaultValue("5") @Min(1) int maxAttempts,
        /* How long a publish waits for the broker's confirm. */
        @DefaultValue("5s") Duration publishConfirmTimeout) {
}
