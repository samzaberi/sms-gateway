package com.example.smsgateway.smpp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.jsmpp.bean.DeliverSm;
import org.jsmpp.bean.OptionalParameter;
import org.junit.jupiter.api.Test;

class DeliveryReceiptParserTest {

    @Test
    void parsesStandardReceiptText() {
        DeliverSm sm = new DeliverSm();
        sm.setShortMessage("id:12345 sub:001 dlvrd:001 submit date:2611281200 done date:2611281201 stat:DELIVRD err:000 text:hi"
                .getBytes(StandardCharsets.ISO_8859_1));

        var r = DeliveryReceiptParser.parse(sm).orElseThrow();
        assertThat(r.messageId()).isEqualTo("12345");
        assertThat(r.stat()).isEqualTo("DELIVRD");
        assertThat(r.err()).isEqualTo("000");
    }

    @Test
    void prefersTlvs() {
        DeliverSm sm = new DeliverSm();
        sm.setShortMessage(new byte[0]);
        sm.setOptionalParameters(
                new OptionalParameter.COctetString(OptionalParameter.Tag.RECEIPTED_MESSAGE_ID.code(), "abc123"),
                new OptionalParameter.Byte(OptionalParameter.Tag.MESSAGE_STATE, (byte) 5));

        var r = DeliveryReceiptParser.parse(sm).orElseThrow();
        assertThat(r.messageId()).isEqualTo("abc123");
        assertThat(r.stat()).isEqualTo("UNDELIV");
    }

    @Test
    void emptyWhenNoId() {
        DeliverSm sm = new DeliverSm();
        sm.setShortMessage("garbage".getBytes(StandardCharsets.ISO_8859_1));
        assertThat(DeliveryReceiptParser.parse(sm)).isEmpty();
    }
}
