package com.example.smsgateway.smpp;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsmpp.bean.DeliverSm;
import org.jsmpp.bean.OptionalParameter;

/**
 * Extracts (message id, stat, err) from a delivery receipt deliver_sm.
 * The receipted_message_id / message_state TLVs win when present; otherwise the
 * "id:... stat:... err:..." text (short_message or message_payload) is parsed leniently,
 * since many SMSCs deviate from the strict SMPP 3.4 appendix B date formats.
 */
public final class DeliveryReceiptParser {

    public record Receipt(String messageId, String stat, String err) {
    }

    private static final Pattern ID = Pattern.compile("(?i)\\bid:\\s*([^\\s]+)");
    private static final Pattern STAT = Pattern.compile("(?i)\\bstat:\\s*([A-Za-z]+)");
    private static final Pattern ERR = Pattern.compile("(?i)\\berr:\\s*([^\\s]+)");

    private static final String[] MESSAGE_STATES = {
            "UNKNOWN", "ENROUTE", "DELIVRD", "EXPIRED", "DELETED", "UNDELIV", "ACCEPTD", "UNKNOWN", "REJECTD"};

    private DeliveryReceiptParser() {
    }

    public static Optional<Receipt> parse(DeliverSm deliverSm) {
        String text = receiptText(deliverSm);

        String id = tlvString(deliverSm, OptionalParameter.Tag.RECEIPTED_MESSAGE_ID)
                .orElseGet(() -> find(ID, text));
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }

        String stat = find(STAT, text);
        if (stat == null) {
            stat = messageStateTlv(deliverSm);
        }
        return Optional.of(new Receipt(id.trim(), stat == null ? "UNKNOWN" : stat.toUpperCase(), find(ERR, text)));
    }

    private static String receiptText(DeliverSm deliverSm) {
        byte[] sm = deliverSm.getShortMessage();
        if (sm != null && sm.length > 0) {
            return new String(sm, StandardCharsets.ISO_8859_1);
        }
        OptionalParameter payload = deliverSm.getOptionalParameter(OptionalParameter.Tag.MESSAGE_PAYLOAD);
        if (payload instanceof OptionalParameter.OctetString octets) {
            return new String(octets.getValue(), StandardCharsets.ISO_8859_1);
        }
        return "";
    }

    private static Optional<String> tlvString(DeliverSm deliverSm, OptionalParameter.Tag tag) {
        OptionalParameter p = deliverSm.getOptionalParameter(tag);
        if (p instanceof OptionalParameter.OctetString octets) {
            // C-Octet string: strip trailing NUL
            String v = new String(octets.getValue(), StandardCharsets.ISO_8859_1).replace("\u0000", "").trim();
            return v.isEmpty() ? Optional.empty() : Optional.of(v);
        }
        return Optional.empty();
    }

    private static String messageStateTlv(DeliverSm deliverSm) {
        OptionalParameter p = deliverSm.getOptionalParameter(OptionalParameter.Tag.MESSAGE_STATE);
        if (p instanceof OptionalParameter.Byte b) {
            int v = b.getValue() & 0xFF;
            return v < MESSAGE_STATES.length ? MESSAGE_STATES[v] : "UNKNOWN";
        }
        return null;
    }

    private static String find(Pattern pattern, String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        Matcher m = pattern.matcher(text);
        return m.find() ? m.group(1) : null;
    }
}
