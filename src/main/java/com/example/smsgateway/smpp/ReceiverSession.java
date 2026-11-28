package com.example.smsgateway.smpp;

import com.example.smsgateway.config.SmppProperties;
import com.example.smsgateway.service.DlrService;
import org.jsmpp.SMPPConstant;
import org.jsmpp.bean.AlertNotification;
import org.jsmpp.bean.BindType;
import org.jsmpp.bean.DataSm;
import org.jsmpp.bean.DeliverSm;
import org.jsmpp.extra.ProcessRequestException;
import org.jsmpp.session.DataSmResult;
import org.jsmpp.session.MessageReceiverListener;
import org.jsmpp.session.SMPPSession;
import org.jsmpp.session.Session;
import org.springframework.stereotype.Component;

/** RX bind: receives deliver_sm, i.e. delivery receipts for messages submitted on the TX bind. */
@Component
public class ReceiverSession extends SmppSessionManager {

    private final DlrService dlrService;

    public ReceiverSession(SmppProperties properties, DlrService dlrService) {
        super(properties, properties.rx(), BindType.BIND_RX, "rx");
        this.dlrService = dlrService;
    }

    @Override
    protected void configure(SMPPSession session) {
        session.setMessageReceiverListener(new MessageReceiverListener() {
            @Override
            public void onAcceptDeliverSm(DeliverSm deliverSm) throws ProcessRequestException {
                handleDeliverSm(deliverSm);
            }

            @Override
            public void onAcceptAlertNotification(AlertNotification alertNotification) {
                log.debug("alert_notification ignored");
            }

            @Override
            public DataSmResult onAcceptDataSm(DataSm dataSm, Session source) throws ProcessRequestException {
                throw new ProcessRequestException("data_sm not supported", SMPPConstant.STAT_ESME_RINVCMDID);
            }
        });
    }

    void handleDeliverSm(DeliverSm deliverSm) throws ProcessRequestException {
        if (!deliverSm.isSmscDeliveryReceipt()) {
            log.info("Ignoring non-DLR deliver_sm from {} to {}", deliverSm.getSourceAddr(), deliverSm.getDestAddress());
            return;
        }
        var receipt = DeliveryReceiptParser.parse(deliverSm);
        if (receipt.isEmpty()) {
            log.warn("Could not parse delivery receipt: {}", new String(deliverSm.getShortMessage()));
            return; // ack anyway; resending an unparseable DLR won't help
        }
        try {
            dlrService.onDeliveryReceipt(receipt.get());
        } catch (RuntimeException e) {
            // Negative response so the SMSC redelivers the receipt later
            log.error("Failed to persist DLR {}", receipt.get(), e);
            throw new ProcessRequestException("DLR processing failed", SMPPConstant.STAT_ESME_RX_T_APPN);
        }
    }
}
