package com.example.smsgateway.smpp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.jsmpp.bean.NumberingPlanIndicator;
import org.jsmpp.bean.TypeOfNumber;
import org.junit.jupiter.api.Test;

class MessageEncoderTest {

    @Test
    void gsmTextUsesDefaultAlphabetWithEscapes() {
        MessageEncoder.EncodedMessage e = MessageEncoder.encode("A€@");
        assertThat(e.dataCoding().toByte()).isEqualTo((byte) 0x00);
        assertThat(e.payload()).containsExactly(0x41, 0x1B, 0x65, 0x00);
    }

    @Test
    void nonGsmTextUsesUcs2() {
        MessageEncoder.EncodedMessage e = MessageEncoder.encode("Привет");
        assertThat(e.dataCoding().toByte()).isEqualTo((byte) 0x08);
        assertThat(new String(e.payload(), StandardCharsets.UTF_16BE)).isEqualTo("Привет");
    }

    @Test
    void sourceAddressTypes() {
        assertThat(MessageEncoder.sourceAddress("ACME"))
                .isEqualTo(new MessageEncoder.Address(TypeOfNumber.ALPHANUMERIC, NumberingPlanIndicator.UNKNOWN, "ACME"));
        assertThat(MessageEncoder.sourceAddress("+254700000000"))
                .isEqualTo(new MessageEncoder.Address(TypeOfNumber.INTERNATIONAL, NumberingPlanIndicator.ISDN, "254700000000"));
        assertThat(MessageEncoder.sourceAddress("22141").ton()).isEqualTo(TypeOfNumber.UNKNOWN);
    }

    @Test
    void destinationStripsPlus() {
        assertThat(MessageEncoder.destinationAddress("+254700000000").value()).isEqualTo("254700000000");
    }
}
