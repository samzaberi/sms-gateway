package com.example.smsgateway.service;

import com.example.smsgateway.smpp.TransmitterSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.MessageListenerContainer;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Consumes {@code sms.submit} only while the TX bind is up, so an SMSC outage leaves messages
 * waiting on the queue instead of using up their retry attempts.
 */
@Component
public class SubmitListenerControl {

    private static final Logger log = LoggerFactory.getLogger(SubmitListenerControl.class);

    private final TransmitterSession transmitter;
    private final RabbitListenerEndpointRegistry registry;

    public SubmitListenerControl(TransmitterSession transmitter, RabbitListenerEndpointRegistry registry) {
        this.transmitter = transmitter;
        this.registry = registry;
    }

    @Scheduled(fixedDelayString = "1s")
    public void sync() {
        MessageListenerContainer container = registry.getListenerContainer(SubmitListener.LISTENER_ID);
        if (container == null) {
            return;
        }
        boolean bound = transmitter.isBound();
        if (bound && !container.isRunning()) {
            log.info("TX bound, starting submit listener");
            container.start();
        } else if (!bound && container.isRunning()) {
            log.info("TX not bound, pausing submit listener");
            container.stop();
        }
    }
}
