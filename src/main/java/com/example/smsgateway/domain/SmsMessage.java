package com.example.smsgateway.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "sms_message")
public class SmsMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "request_id", nullable = false, unique = true, length = 64)
    private String requestId;

    @Column(nullable = false, length = 20)
    private String msisdn;

    @Column(name = "sender_name", nullable = false, length = 16)
    private String senderName;

    @Column(nullable = false, columnDefinition = "text")
    private String message;

    @Column(name = "message_id", unique = true, length = 64)
    private String messageId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private MessageStatus status;

    @Column(name = "error_code", length = 32)
    private String errorCode;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "submitted_at")
    private Instant submittedAt;

    @Column(name = "dlr_received_at")
    private Instant dlrReceivedAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected SmsMessage() {
    }

    public SmsMessage(String requestId, String msisdn, String senderName, String message) {
        this.requestId = requestId;
        this.msisdn = msisdn;
        this.senderName = senderName;
        this.message = message;
        this.status = MessageStatus.PENDING;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
        if (nextAttemptAt == null) {
            nextAttemptAt = now;
        }
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public Long getId() { return id; }
    public String getRequestId() { return requestId; }
    public String getMsisdn() { return msisdn; }
    public String getSenderName() { return senderName; }
    public String getMessage() { return message; }
    public String getMessageId() { return messageId; }
    public MessageStatus getStatus() { return status; }
    public String getErrorCode() { return errorCode; }
    public int getAttempts() { return attempts; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getSubmittedAt() { return submittedAt; }
    public Instant getDlrReceivedAt() { return dlrReceivedAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
