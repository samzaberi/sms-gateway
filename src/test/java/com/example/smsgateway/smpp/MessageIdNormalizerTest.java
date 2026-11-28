package com.example.smsgateway.smpp;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.smsgateway.smpp.MessageIdNormalizer.IdFormat;
import org.junit.jupiter.api.Test;

class MessageIdNormalizerTest {

    @Test
    void asIsOnlyTrims() {
        var n = new MessageIdNormalizer(IdFormat.AS_IS);
        assertThat(n.fromSubmitResponse(" AbC ")).isEqualTo("AbC");
        assertThat(n.fromDeliveryReceipt("AbC")).isEqualTo("AbC");
    }

    @Test
    void submitHexDlrDecimalMatch() {
        var n = new MessageIdNormalizer(IdFormat.SUBMIT_HEX_DLR_DECIMAL);
        assertThat(n.fromSubmitResponse("00FF")).isEqualTo(n.fromDeliveryReceipt("255"));
    }

    @Test
    void submitDecimalDlrHexMatch() {
        var n = new MessageIdNormalizer(IdFormat.SUBMIT_DECIMAL_DLR_HEX);
        assertThat(n.fromSubmitResponse("255")).isEqualTo(n.fromDeliveryReceipt("ff"));
    }

    @Test
    void nonNumericIdsFallBackToAsIs() {
        var n = new MessageIdNormalizer(IdFormat.SUBMIT_DECIMAL_DLR_HEX);
        assertThat(n.fromDeliveryReceipt("xyz-1")).isEqualTo("xyz-1");
    }
}
