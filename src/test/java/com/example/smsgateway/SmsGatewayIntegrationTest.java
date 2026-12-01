package com.example.smsgateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.smsgateway.config.RabbitConfig;
import com.example.smsgateway.domain.MessageStatus;
import com.example.smsgateway.domain.SmsMessage;
import com.example.smsgateway.domain.SmsMessageRepository;
import com.example.smsgateway.queue.SubmitSmsCommand;
import com.example.smsgateway.smpp.ReceiverSession;
import com.example.smsgateway.smpp.TransmitterSession;
import com.example.smsgateway.support.SmscSimulator;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.jsmpp.SMPPConstant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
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
import org.testcontainers.rabbitmq.RabbitMQContainer;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@DirtiesContext
class SmsGatewayIntegrationTest {

    static final int MAX_ATTEMPTS = 3;

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Container
    @ServiceConnection
    static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4-management-alpine");

    static SmscSimulator smsc;

    @DynamicPropertySource
    static void smppProperties(DynamicPropertyRegistry registry) throws Exception {
        smsc = new SmscSimulator();
        registry.add("smpp.host", () -> "localhost");
        registry.add("smpp.port", smsc::port);
        registry.add("smpp.tx.system-id", () -> "tx_test");
        registry.add("smpp.rx.system-id", () -> "rx_test");
        registry.add("smpp.reconnect-delay", () -> "200ms");
        registry.add("smpp.dlr.unmatched-retry-interval", () -> "300ms");
        registry.add("sms.queue.retry-delay", () -> "300ms");
        registry.add("sms.queue.max-attempts", () -> MAX_ATTEMPTS);
    }

    @AfterAll
    static void stopSmsc() throws Exception {
        smsc.close();
    }

    @Autowired MockMvc mvc;
    @Autowired SmsMessageRepository repository;
    @Autowired TransmitterSession tx;
    @Autowired ReceiverSession rx;
    @Autowired RabbitTemplate rabbitTemplate;

    @BeforeEach
    void waitForBinds() {
        smsc.clearSubmitErrors();
        smsc.dlrDelayMs(200);
        smsc.dlrStat("DELIVRD");
        await().atMost(Duration.ofSeconds(10)).until(() -> tx.isBound() && rx.isBound() && smsc.rxBound());
    }

    @Test
    void bindsTxAndRxWithSeparateSystemIds() {
        assertThat(smsc.binds()).contains("BIND_TX:tx_test", "BIND_RX:rx_test");
    }

    @Test
    void submitsMessageAndAppliesDeliveryReport() throws Exception {
        Instant before = Instant.now();
        send("req-1", "+254700000001", "Hello {world}", "ACME")
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.requestId").value("req-1"))
                .andExpect(jsonPath("$.status").value("QUEUED"));

        SmsMessage delivered = awaitStatus("req-1", MessageStatus.DELIVERED);
        assertThat(delivered.getMessageId()).isNotBlank();
        assertThat(delivered.getMsisdn()).isEqualTo("254700000001");
        assertThat(delivered.getCreatedAt()).isAfterOrEqualTo(before.minusMillis(1));
        assertThat(delivered.getSubmittedAt()).isAfterOrEqualTo(delivered.getCreatedAt());
        assertThat(delivered.getDlrReceivedAt()).isNotNull();

        SmscSimulator.Submitted sent = submittedAs(delivered);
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
        send("req-2", "254700000002", text, "ACME").andExpect(status().isAccepted());

        SmsMessage m = awaitStatus("req-2", MessageStatus.UNDELIVERABLE);
        SmscSimulator.Submitted sent = submittedAs(m);
        assertThat(sent.dataCoding()).isEqualTo((byte) 0x08);
        assertThat(new String(sent.payload(), StandardCharsets.UTF_16BE)).isEqualTo(text);
    }

    @Test
    void dlrArrivingBeforeSubmitIsRecordedIsStillMatched() throws Exception {
        smsc.dlrDelayMs(0);
        send("req-3", "254700000003", "race", "254700999999").andExpect(status().isAccepted());

        awaitStatus("req-3", MessageStatus.DELIVERED);
    }

    @Test
    void duplicateRequestIdIsRejectedOnceRecorded() throws Exception {
        send("req-dup", "254700000004", "x", "ACME").andExpect(status().isAccepted());
        awaitStatus("req-dup", MessageStatus.DELIVERED);

        send("req-dup", "254700000004", "x", "ACME")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.existing.requestId").value("req-dup"));
    }

    @Test
    void statusIsNotFoundUntilSubmitted() throws Exception {
        mvc.perform(get("/api/v1/sms/never-sent")).andExpect(status().isNotFound());
    }

    @Test
    void transientFailureIsRetriedThenSubmittedOnce() throws Exception {
        smsc.failNextSubmits(SMPPConstant.STAT_ESME_RTHROTTLED, MAX_ATTEMPTS - 1);
        send("req-retry", "254700000005", "retry me", "ACME").andExpect(status().isAccepted());

        SmsMessage m = awaitStatus("req-retry", MessageStatus.DELIVERED);
        assertThat(smsc.submitted().stream().filter(s -> s.destination().equals("254700000005"))).hasSize(1);
        assertThat(m.getMessageId()).isEqualTo(submittedAs(m).messageId());
    }

    @Test
    void permanentRejectGoesToDlqWithoutRecord() throws Exception {
        smsc.failNextSubmits(SMPPConstant.STAT_ESME_RINVDSTADR, 1);
        send("req-reject", "254700000006", "bad dest", "ACME").andExpect(status().isAccepted());

        Message dead = awaitDeadLetter("req-reject");
        assertThat(dead.getMessageProperties().<String>getHeader(RabbitConfig.ERROR_CODE_HEADER))
                .isEqualTo("SMPP_0x%08X".formatted(SMPPConstant.STAT_ESME_RINVDSTADR));
        assertThat(dead.getMessageProperties().<Integer>getHeader(RabbitConfig.ATTEMPTS_HEADER)).isEqualTo(1);
        assertThat(repository.findByRequestId("req-reject")).isEmpty();
    }

    @Test
    void retriesRunningOutGoToDlq() throws Exception {
        smsc.failNextSubmits(SMPPConstant.STAT_ESME_RMSGQFUL, MAX_ATTEMPTS);
        send("req-exhausted", "254700000007", "never", "ACME").andExpect(status().isAccepted());

        Message dead = awaitDeadLetter("req-exhausted");
        assertThat(dead.getMessageProperties().<Integer>getHeader(RabbitConfig.ATTEMPTS_HEADER))
                .isEqualTo(MAX_ATTEMPTS);
        assertThat(repository.findByRequestId("req-exhausted")).isEmpty();
    }

    private org.springframework.test.web.servlet.ResultActions send(String requestId, String msisdn, String message,
                                                                     String sender) throws Exception {
        return mvc.perform(post("/api/v1/sms").contentType(MediaType.APPLICATION_JSON).content("""
                {"requestId":"%s","msisdn":"%s","message":"%s","senderName":"%s"}
                """.formatted(requestId, msisdn, message, sender)));
    }

    private SmscSimulator.Submitted submittedAs(SmsMessage m) {
        return smsc.submitted().stream().filter(s -> s.messageId().equals(m.getMessageId())).findFirst().orElseThrow();
    }

    private SmsMessage awaitStatus(String requestId, MessageStatus expected) {
        await().atMost(Duration.ofSeconds(10)).until(
                () -> repository.findByRequestId(requestId).map(SmsMessage::getStatus).orElse(null) == expected);
        return repository.findByRequestId(requestId).orElseThrow();
    }

    /** Drains the DLQ until the message for {@code requestId} shows up. */
    private Message awaitDeadLetter(String requestId) {
        AtomicReference<Message> found = new AtomicReference<>();
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            Message m = rabbitTemplate.receive(RabbitConfig.DLQ, 500);
            if (m != null && rabbitTemplate.getMessageConverter().fromMessage(m) instanceof SubmitSmsCommand c
                    && c.requestId().equals(requestId)) {
                found.set(m);
            }
            return found.get() != null;
        });
        return found.get();
    }
}
