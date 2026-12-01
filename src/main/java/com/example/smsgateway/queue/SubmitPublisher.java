package com.example.smsgateway.queue;

import com.example.smsgateway.config.QueueProperties;
import java.util.Map;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/**
 * Publishes persistent messages and blocks until the broker confirms them, so a caller only
 * treats a message as handed off once RabbitMQ has taken responsibility for it.
 */
@Component
public class SubmitPublisher {

    private final RabbitTemplate rabbitTemplate;
    private final long confirmTimeoutMillis;

    public SubmitPublisher(RabbitTemplate rabbitTemplate, QueueProperties properties) {
        this.rabbitTemplate = rabbitTemplate;
        this.confirmTimeoutMillis = properties.publishConfirmTimeout().toMillis();
    }

    /**
     * @throws AmqpException if the publish fails, the broker nacks it or the confirm times out
     */
    public void publish(String queue, SubmitSmsCommand command, Map<String, ?> headers) {
        rabbitTemplate.invoke(ops -> {
            ops.convertAndSend("", queue, command, message -> {
                headers.forEach((name, value) -> message.getMessageProperties().setHeader(name, value));
                return message;
            });
            ops.waitForConfirmsOrDie(confirmTimeoutMillis);
            return null;
        });
    }
}
