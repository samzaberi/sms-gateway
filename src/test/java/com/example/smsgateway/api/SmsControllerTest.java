package com.example.smsgateway.api;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.smsgateway.domain.SmsMessage;
import com.example.smsgateway.queue.SubmitSmsCommand;
import com.example.smsgateway.service.SmsService;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(SmsController.class)
class SmsControllerTest {

    private static final String BODY = """
            {"requestId":"r1","msisdn":"254700000000","message":"hi","senderName":"ACME"}
            """;

    @Autowired MockMvc mvc;
    @MockitoBean SmsService smsService;

    @Test
    void acceptsValidRequest() throws Exception {
        given(smsService.accept("r1", "254700000000", "ACME", "hi"))
                .willReturn(new SubmitSmsCommand("r1", "254700000000", "ACME", "hi", Instant.now()));

        mvc.perform(post("/api/v1/sms").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.requestId").value("r1"))
                .andExpect(jsonPath("$.status").value("QUEUED"));
    }

    @Test
    void rejectsInvalidRequest() throws Exception {
        mvc.perform(post("/api/v1/sms").contentType(MediaType.APPLICATION_JSON).content("""
                        {"requestId":"","msisdn":"abc","message":"","senderName":"WAY_TOO_LONG_SENDER"}
                        """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.requestId").exists())
                .andExpect(jsonPath("$.errors.msisdn").exists())
                .andExpect(jsonPath("$.errors.message").exists())
                .andExpect(jsonPath("$.errors.senderName").exists());
    }

    @Test
    void duplicateReturnsConflict() throws Exception {
        given(smsService.accept(anyString(), anyString(), anyString(), anyString()))
                .willThrow(new SmsService.DuplicateRequestException(
                        new SmsMessage("r1", "254700000000", "ACME", "hi", "1001", Instant.now())));

        mvc.perform(post("/api/v1/sms").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.existing.status").value("SUBMITTED"))
                .andExpect(jsonPath("$.existing.messageId").value("1001"));
    }

    @Test
    void queueUnavailableReturns503() throws Exception {
        given(smsService.accept(anyString(), anyString(), anyString(), anyString()))
                .willThrow(new AmqpException("publish not confirmed"));

        mvc.perform(post("/api/v1/sms").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.title").value("Queue unavailable"));
    }

    @Test
    void unknownRequestIdIs404() throws Exception {
        given(smsService.find("nope")).willReturn(Optional.empty());
        mvc.perform(get("/api/v1/sms/nope")).andExpect(status().isNotFound());
    }
}
