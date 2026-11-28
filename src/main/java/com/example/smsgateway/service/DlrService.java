package com.example.smsgateway.service;

import com.example.smsgateway.config.SmppProperties;
import com.example.smsgateway.domain.MessageStatus;
import com.example.smsgateway.domain.SmsMessageRepository;
import com.example.smsgateway.domain.UnmatchedDlr;
import com.example.smsgateway.domain.UnmatchedDlrRepository;
import com.example.smsgateway.smpp.DeliveryReceiptParser.Receipt;
import com.example.smsgateway.smpp.MessageIdNormalizer;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Maps delivery receipts to submitted messages via the SMSC message id.
 * A DLR can arrive before the submit result is committed; such receipts are parked in
 * {@code unmatched_dlr} and applied once the message id is known.
 */
@Service
public class DlrService {

    private static final Logger log = LoggerFactory.getLogger(DlrService.class);

    private final SmsMessageRepository messages;
    private final UnmatchedDlrRepository unmatched;
    private final MessageIdNormalizer normalizer;
    private final SmppProperties properties;

    public DlrService(SmsMessageRepository messages, UnmatchedDlrRepository unmatched,
                      MessageIdNormalizer normalizer, SmppProperties properties) {
        this.messages = messages;
        this.unmatched = unmatched;
        this.normalizer = normalizer;
        this.properties = properties;
    }

    @Transactional
    public void onDeliveryReceipt(Receipt receipt) {
        String messageId = normalizer.fromDeliveryReceipt(receipt.messageId());
        String err = truncate(receipt.err(), 16);
        if (apply(messageId, receipt.stat(), err)) {
            log.info("DLR applied: messageId={} stat={} err={}", messageId, receipt.stat(), err);
        } else {
            log.info("DLR for unknown messageId={} (stat={}), parking it", messageId, receipt.stat());
            unmatched.save(new UnmatchedDlr(messageId, truncate(receipt.stat(), 16), err, Instant.now()));
        }
    }

    /** Applies any parked DLRs for a message id that has just been recorded. */
    @Transactional
    public void reconcile(String messageId) {
        List<UnmatchedDlr> parked = unmatched.findByMessageIdOrderByReceivedAtAsc(messageId);
        if (parked.isEmpty()) {
            return;
        }
        for (UnmatchedDlr d : parked) {
            apply(d.getMessageId(), d.getStat(), d.getErr());
        }
        unmatched.deleteAll(parked);
        log.info("Applied {} parked DLR(s) for messageId={}", parked.size(), messageId);
    }

    @Scheduled(fixedDelayString = "${smpp.dlr.unmatched-retry-interval:30s}")
    @Transactional
    public void reconcileUnmatched() {
        for (UnmatchedDlr d : unmatched.findTop500ByOrderByReceivedAtAsc()) {
            if (apply(d.getMessageId(), d.getStat(), d.getErr())) {
                unmatched.delete(d);
            }
        }
        int purged = unmatched.deleteOlderThan(Instant.now().minus(properties.dlr().unmatchedTtl()));
        if (purged > 0) {
            log.warn("Purged {} DLR(s) that never matched a submitted message", purged);
        }
    }

    private boolean apply(String messageId, String stat, String err) {
        MessageStatus status = MessageStatus.fromReceiptStat(stat);
        return messages.applyDeliveryReceipt(messageId, status, err, Instant.now()) > 0;
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
