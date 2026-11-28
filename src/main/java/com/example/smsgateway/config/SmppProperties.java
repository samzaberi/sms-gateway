package com.example.smsgateway.config;

import com.example.smsgateway.smpp.MessageIdNormalizer.IdFormat;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "smpp")
public record SmppProperties(
        @NotBlank String host,
        @Min(1) int port,
        @Valid @NotNull Credentials tx,
        @Valid @NotNull Credentials rx,
        @DefaultValue("30s") Duration enquireLinkInterval,
        @DefaultValue("10s") Duration transactionTimeout,
        @DefaultValue("15s") Duration bindTimeout,
        @DefaultValue("5s") Duration reconnectDelay,
        @DefaultValue("60s") Duration reconnectMaxDelay,
        @DefaultValue("50") @Min(1) int submitTps,
        @Valid @DefaultValue Worker worker,
        @Valid @DefaultValue Dlr dlr) {

    public record Credentials(@NotBlank String systemId, String password, @DefaultValue("") String systemType) {
    }

    public record Worker(
            @DefaultValue("500ms") Duration pollInterval,
            @DefaultValue("100") @Min(1) int batchSize,
            @DefaultValue("5") @Min(1) int maxAttempts,
            @DefaultValue("5s") Duration retryBaseDelay,
            @DefaultValue("5m") Duration stuckSubmittingTimeout) {
    }

    public record Dlr(
            @DefaultValue("AS_IS") IdFormat idFormat,
            @DefaultValue("30s") Duration unmatchedRetryInterval,
            @DefaultValue("24h") Duration unmatchedTtl) {
    }
}
