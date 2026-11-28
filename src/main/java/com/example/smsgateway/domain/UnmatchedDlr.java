package com.example.smsgateway.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "unmatched_dlr")
public class UnmatchedDlr {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "message_id", nullable = false, length = 64)
    private String messageId;

    @Column(nullable = false, length = 16)
    private String stat;

    @Column(length = 16)
    private String err;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    protected UnmatchedDlr() {
    }

    public UnmatchedDlr(String messageId, String stat, String err, Instant receivedAt) {
        this.messageId = messageId;
        this.stat = stat;
        this.err = err;
        this.receivedAt = receivedAt;
    }

    public Long getId() { return id; }
    public String getMessageId() { return messageId; }
    public String getStat() { return stat; }
    public String getErr() { return err; }
    public Instant getReceivedAt() { return receivedAt; }
}
