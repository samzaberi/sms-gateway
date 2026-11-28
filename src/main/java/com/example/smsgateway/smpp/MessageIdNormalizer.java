package com.example.smsgateway.smpp;

import com.example.smsgateway.config.SmppProperties;
import java.math.BigInteger;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Many SMSCs return the message id in submit_sm_resp in one radix and in the delivery receipt
 * in another. Both ids are converted to one canonical form so they can be matched in the DB.
 */
@Component
public class MessageIdNormalizer {

    public enum IdFormat {
        /** Ids are identical in submit_sm_resp and DLR. */
        AS_IS,
        /** submit_sm_resp id is hexadecimal, DLR id is decimal. Canonical form: lowercase hex. */
        SUBMIT_HEX_DLR_DECIMAL,
        /** submit_sm_resp id is decimal, DLR id is hexadecimal. Canonical form: decimal. */
        SUBMIT_DECIMAL_DLR_HEX
    }

    private final IdFormat format;

    @Autowired
    public MessageIdNormalizer(SmppProperties properties) {
        this(properties.dlr().idFormat());
    }

    public MessageIdNormalizer(IdFormat format) {
        this.format = format;
    }

    public String fromSubmitResponse(String id) {
        return switch (format) {
            case AS_IS -> trim(id);
            case SUBMIT_HEX_DLR_DECIMAL -> convert(id, 16, 16);
            case SUBMIT_DECIMAL_DLR_HEX -> convert(id, 10, 10);
        };
    }

    public String fromDeliveryReceipt(String id) {
        return switch (format) {
            case AS_IS -> trim(id);
            case SUBMIT_HEX_DLR_DECIMAL -> convert(id, 10, 16);
            case SUBMIT_DECIMAL_DLR_HEX -> convert(id, 16, 10);
        };
    }

    private static String convert(String id, int fromRadix, int toRadix) {
        String value = trim(id);
        if (value == null || value.isEmpty()) {
            return value;
        }
        try {
            return new BigInteger(value, fromRadix).toString(toRadix).toLowerCase(Locale.ROOT);
        } catch (NumberFormatException e) {
            return value;
        }
    }

    private static String trim(String id) {
        return id == null ? null : id.trim();
    }
}
