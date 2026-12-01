package com.example.smsgateway.config;

import com.example.smsgateway.queue.SubmitSmsCommand;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Queue topology. Everything goes through the default exchange with routing key = queue name.
 *
 * <pre>
 *   API ──► sms.submit ──► SubmitListener ──► SMSC
 *               ▲   │ (reject)       │
 *   (TTL expiry)│   ▼                ├─ transient ─► sms.submit.retry ──┘
 *               │ sms.submit.dlq ◄───┤─ permanent / out of attempts
 *                                    └─ submitted, DB write failed ─► sms.submit.unrecorded
 * </pre>
 *
 * Boot's auto-configured {@code RabbitTemplate} and listener container factory pick up the
 * {@link MessageConverter} bean declared here.
 */
@Configuration
public class RabbitConfig {

    public static final String SUBMIT_QUEUE = "sms.submit";
    public static final String RETRY_QUEUE = "sms.submit.retry";
    public static final String DLQ = "sms.submit.dlq";
    public static final String UNRECORDED_QUEUE = "sms.submit.unrecorded";

    public static final String ATTEMPT_HEADER = "x-attempt";
    public static final String ATTEMPTS_HEADER = "x-attempts";
    public static final String ERROR_CODE_HEADER = "x-error-code";
    public static final String MESSAGE_ID_HEADER = "x-message-id";

    /**
     * Messages the listener rejects without requeue (e.g. a body that cannot be converted) are
     * dead-lettered to the DLQ instead of being dropped.
     */
    @Bean
    Queue submitQueue() {
        return QueueBuilder.durable(SUBMIT_QUEUE)
                .deadLetterExchange("")
                .deadLetterRoutingKey(DLQ)
                .build();
    }

    /** Fixed per-queue TTL: every message waits the same delay, so there is no head-of-line blocking. */
    @Bean
    Queue retryQueue(QueueProperties properties) {
        return QueueBuilder.durable(RETRY_QUEUE)
                .ttl(Math.toIntExact(properties.retryDelay().toMillis()))
                .deadLetterExchange("")
                .deadLetterRoutingKey(SUBMIT_QUEUE)
                .build();
    }

    @Bean
    Queue deadLetterQueue() {
        return QueueBuilder.durable(DLQ).build();
    }

    @Bean
    Queue unrecordedQueue() {
        return QueueBuilder.durable(UNRECORDED_QUEUE).build();
    }

    /**
     * The listener converts to its parameter type; the trusted package lets anything else (e.g.
     * tooling that reads the DLQ) convert by the {@code __TypeId__} header.
     */
    @Bean
    MessageConverter jsonMessageConverter() {
        return new JacksonJsonMessageConverter(SubmitSmsCommand.class.getPackageName());
    }
}
