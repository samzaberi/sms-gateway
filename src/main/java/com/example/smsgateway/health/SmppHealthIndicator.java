package com.example.smsgateway.health;

import com.example.smsgateway.smpp.ReceiverSession;
import com.example.smsgateway.smpp.TransmitterSession;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

@Component("smpp")
public class SmppHealthIndicator implements HealthIndicator {

    private final TransmitterSession tx;
    private final ReceiverSession rx;

    public SmppHealthIndicator(TransmitterSession tx, ReceiverSession rx) {
        this.tx = tx;
        this.rx = rx;
    }

    @Override
    public Health health() {
        Health.Builder builder = tx.isBound() && rx.isBound() ? Health.up() : Health.down();
        return builder
                .withDetail("tx", tx.systemId() + " " + tx.state())
                .withDetail("rx", rx.systemId() + " " + rx.state())
                .build();
    }
}
