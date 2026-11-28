package com.example.smsgateway.api;

import com.example.smsgateway.domain.SmsMessage;
import com.example.smsgateway.service.SmsService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/sms")
public class SmsController {

    private final SmsService smsService;

    public SmsController(SmsService smsService) {
        this.smsService = smsService;
    }

    /** Queues the SMS; it is submitted asynchronously. Poll GET for status. */
    @PostMapping
    public ResponseEntity<SmsResponse> send(@Valid @RequestBody SmsRequest request) {
        SmsMessage saved = smsService.accept(request.requestId(), request.msisdn(), request.senderName(),
                request.message());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(SmsResponse.from(saved));
    }

    @GetMapping("/{requestId}")
    public ResponseEntity<SmsResponse> status(@PathVariable String requestId) {
        return smsService.find(requestId)
                .map(SmsResponse::from)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
