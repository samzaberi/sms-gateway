package com.example.smsgateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.smsgateway.domain.MessageStatus;
import com.example.smsgateway.domain.SmsMessage;
import com.example.smsgateway.domain.SmsMessageRepository;
import com.example.smsgateway.smpp.ReceiverSession;
import com.example.smsgateway.smpp.TransmitterSession;
import com.example.smsgateway.support.SmscSimulator;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@DirtiesContext
class SmsGatewayIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    static SmscSimulator smsc;

    @DynamicPropertySource
    static void smppProperties(DynamicPropertyRegistry registry) throws Exception {
        smsc = new SmscSimulator();
        registry.add("smpp.host", () -> "localhost");
        registry.add("smpp.port", smsc::port);
        registry.add("smpp.tx.system-id", () -> "tx_test");
        registry.add("smpp.rx.system-id", () -> "rx_test");
        registry.add("smpp.reconnect-delay", () -> "200ms");
        registry.add("smpp.worker.poll-interval", () -> "100ms");
        registry.add("smpp.dlr.unmatched-retry-interval", () -> "300ms");
    }

    @AfterAll
    static void stopSmsc() throws Exception {
        smsc.close();
    }

    @Autowired MockMvc mvc;
    @Autowired SmsMessageRepository repository;
    @Autowired TransmitterSession tx;
    @Autowired ReceiverSession rx;

    @BeforeEach
    void waitForBinds() {
        await().atMost(Duration.ofSeconds(10)).until(() -> tx.isBound() && rx.isBound() && smsc.rxBound());
    }

    @Test
    void bindsTxAndRxWithSeparateSystemIds() {
        assertThat(smsc.binds()).contains("BIND_TX:tx_test", "BIND_RX:rx_test");
    }

    @Test
    void submitsMessageAndAppliesDeliveryReport() throws Exception {
        smsc.dlrDelayMs(200);
        smsc.dlrStat("DELIVRD");
        mvc.perform(post("/api/v1/sms").contentType(MediaType.APPLICATION_JSON).content("""
                        {"requestId":"req-1","msisdn":"+254700000001","message":"Hello {world}","senderName":"ACME"}
                        """))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"));

        SmsMessage delivered = awaitStatus("req-1", MessageStatus.DELIVERED);
        assertThat(delivered.getMessageId()).isNotBlank();
        assertThat(delivered.getSubmittedAt()).isNotNull();
        assertThat(delivered.getDlrReceivedAt()).isNotNull();

        SmscSimulator.Submitted sent = smsc.submitted().stream()
                .filter(s -> s.messageId().equals(delivered.getMessageId())).findFirst().orElseThrow();
        assertThat(sent.destination()).isEqualTo("254700000001");
        assertThat(sent.source()).isEqualTo("ACME");
        assertThat(sent.dataCoding()).isEqualTo((byte) 0);
        assertThat(sent.payload()).hasSize("Hello {world}".length() + 2); // { and } are GSM escapes

        mvc.perform(get("/api/v1/sms/req-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DELIVERED"))
                .andExpect(jsonPath("$.messageId").value(delivered.getMessageId()));
    }

    @Test
    void longUnicodeMessageGoesInMessagePayload() throws Exception {
        String text = "Habari 😀 ".repeat(30);
        smsc.dlrStat("UNDELIV");
        mvc.perform(post("/api/v1/sms").contentType(MediaType.APPLICATION_JSON).content("""
                        {"requestId":"req-2","msisdn":"254700000002","message":"%s","senderName":"ACME"}
                        """.formatted(text)))
                .andExpect(status().isAccepted());

        SmsMessage m = awaitStatus("req-2", MessageStatus.UNDELIVERABLE);
        SmscSimulator.Submitted sent = smsc.submitted().stream()
                .filter(s -> s.messageId().equals(m.getMessageId())).findFirst().orElseThrow();
        assertThat(sent.dataCoding()).isEqualTo((byte) 0x08);
        assertThat(new String(sent.payload(), StandardCharsets.UTF_16BE)).isEqualTo(text);
    }

    @Test
    void dlrArrivingBeforeSubmitIsRecordedIsStillMatched() throws Exception {
        smsc.dlrDelayMs(0);
        smsc.dlrStat("DELIVRD");
        mvc.perform(post("/api/v1/sms").contentType(MediaType.APPLICATION_JSON).content("""
                        {"requestId":"req-3","msisdn":"254700000003","message":"race","senderName":"254700999999"}
                        """))
                .andExpect(status().isAccepted());

        awaitStatus("req-3", MessageStatus.DELIVERED);
    }

    @Test
    void duplicateRequestIdIsRejected() throws Exception {
        String body = """
                {"requestId":"req-dup","msisdn":"254700000004","message":"x","senderName":"ACME"}
                """;
        mvc.perform(post("/api/v1/sms").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted());
        mvc.perform(post("/api/v1/sms").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.existing.requestId").value("req-dup"));
    }

    private SmsMessage awaitStatus(String requestId, MessageStatus expected) {
        await().atMost(Duration.ofSeconds(10)).until(
                () -> repository.findByRequestId(requestId).map(SmsMessage::getStatus).orElse(null) == expected);
        return repository.findByRequestId(requestId).orElseThrow();
    }
}
