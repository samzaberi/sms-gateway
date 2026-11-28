package com.example.smsgateway.smpp;

import com.example.smsgateway.config.SmppProperties;
import java.io.IOException;
import org.jsmpp.InvalidResponseException;
import org.jsmpp.PDUException;
import org.jsmpp.bean.BindType;
import org.jsmpp.bean.ESMClass;
import org.jsmpp.bean.OptionalParameter;
import org.jsmpp.bean.RegisteredDelivery;
import org.jsmpp.bean.SMSCDeliveryReceipt;
import org.jsmpp.extra.NegativeResponseException;
import org.jsmpp.extra.ResponseTimeoutException;
import org.jsmpp.session.SMPPSession;
import org.springframework.stereotype.Component;

/** TX bind: only used to send submit_sm. */
@Component
public class TransmitterSession extends SmppSessionManager {

    private static final byte[] EMPTY = new byte[0];
    private static final RegisteredDelivery DELIVERY_RECEIPT = new RegisteredDelivery(SMSCDeliveryReceipt.SUCCESS_FAILURE);

    public TransmitterSession(SmppProperties properties) {
        super(properties, properties.tx(), BindType.BIND_TX, "tx");
    }

    /**
     * Submits the text in a single submit_sm using the message_payload TLV and requests a delivery receipt.
     *
     * @return the SMSC message id from submit_sm_resp (not normalized)
     */
    public String submit(String sender, String msisdn, String text)
            throws PDUException, ResponseTimeoutException, InvalidResponseException, NegativeResponseException,
            IOException {
        SMPPSession s = session();
        if (s == null || !s.getSessionState().isTransmittable()) {
            throw new NotBoundException("TX session not bound");
        }
        MessageEncoder.Address source = MessageEncoder.sourceAddress(sender);
        MessageEncoder.Address dest = MessageEncoder.destinationAddress(msisdn);
        MessageEncoder.EncodedMessage encoded = MessageEncoder.encode(text);

        return s.submitShortMessage(
                null,
                source.ton(), source.npi(), source.value(),
                dest.ton(), dest.npi(), dest.value(),
                new ESMClass(),
                (byte) 0,           // protocol_id
                (byte) 1,           // priority_flag
                null,               // schedule_delivery_time
                null,               // validity_period
                DELIVERY_RECEIPT,
                (byte) 0,           // replace_if_present
                encoded.dataCoding(),
                (byte) 0,           // sm_default_msg_id
                EMPTY,              // short_message must be empty when message_payload is used
                new OptionalParameter.OctetString(OptionalParameter.Tag.MESSAGE_PAYLOAD.code(), encoded.payload()))
                .getMessageId();
    }

    public static class NotBoundException extends IOException {
        public NotBoundException(String message) {
            super(message);
        }
    }
}
