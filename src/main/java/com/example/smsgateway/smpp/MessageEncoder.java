package com.example.smsgateway.smpp;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.jsmpp.bean.Alphabet;
import org.jsmpp.bean.GeneralDataCoding;
import org.jsmpp.bean.NumberingPlanIndicator;
import org.jsmpp.bean.TypeOfNumber;

/**
 * Chooses data_coding and produces the payload bytes, plus TON/NPI for addresses.
 * Text that fits the GSM 03.38 alphabet is sent as data_coding 0 (unpacked septets, one per octet);
 * anything else is sent as UCS2 (UTF-16BE).
 */
public final class MessageEncoder {

    private static final String GSM_BASIC =
            "@£$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞ\u001BÆæßÉ !\"#¤%&'()*+,-./0123456789:;<=>?"
                    + "¡ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑÜ§¿abcdefghijklmnopqrstuvwxyzäöñüà";

    private static final byte ESCAPE = 0x1B;
    private static final Map<Character, Byte> BASIC = new HashMap<>();
    private static final Map<Character, Byte> EXTENSION = Map.of(
            '\f', (byte) 0x0A, '^', (byte) 0x14, '{', (byte) 0x28, '}', (byte) 0x29, '\\', (byte) 0x2F,
            '[', (byte) 0x3C, '~', (byte) 0x3D, ']', (byte) 0x3E, '|', (byte) 0x40, '€', (byte) 0x65);

    static {
        if (GSM_BASIC.length() != 128) {
            throw new IllegalStateException("GSM basic table must have 128 entries, has " + GSM_BASIC.length());
        }
        for (int i = 0; i < GSM_BASIC.length(); i++) {
            if (i != ESCAPE) {
                BASIC.put(GSM_BASIC.charAt(i), (byte) i);
            }
        }
    }

    public record EncodedMessage(GeneralDataCoding dataCoding, byte[] payload) {
    }

    public record Address(TypeOfNumber ton, NumberingPlanIndicator npi, String value) {
    }

    private MessageEncoder() {
    }

    public static boolean isGsm7(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!BASIC.containsKey(c) && !EXTENSION.containsKey(c)) {
                return false;
            }
        }
        return true;
    }

    public static EncodedMessage encode(String text) {
        if (isGsm7(text)) {
            return new EncodedMessage(new GeneralDataCoding(Alphabet.ALPHA_DEFAULT), toGsm7Unpacked(text));
        }
        return new EncodedMessage(new GeneralDataCoding(Alphabet.ALPHA_UCS2), text.getBytes(StandardCharsets.UTF_16BE));
    }

    static byte[] toGsm7Unpacked(String text) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(text.length() + 8);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            Byte b = BASIC.get(c);
            if (b != null) {
                out.write(b);
            } else {
                out.write(ESCAPE);
                out.write(EXTENSION.get(c));
            }
        }
        return out.toByteArray();
    }

    /** Alphanumeric senders use TON 5; long numerics are international; short codes stay unknown. */
    public static Address sourceAddress(String sender) {
        String value = sender.trim();
        String digits = value.startsWith("+") ? value.substring(1) : value;
        if (!digits.chars().allMatch(Character::isDigit)) {
            return new Address(TypeOfNumber.ALPHANUMERIC, NumberingPlanIndicator.UNKNOWN, value);
        }
        if (digits.length() >= 9) {
            return new Address(TypeOfNumber.INTERNATIONAL, NumberingPlanIndicator.ISDN, digits);
        }
        return new Address(TypeOfNumber.UNKNOWN, NumberingPlanIndicator.ISDN, digits);
    }

    public static Address destinationAddress(String msisdn) {
        String digits = msisdn.trim();
        if (digits.startsWith("+")) {
            digits = digits.substring(1);
        }
        return new Address(TypeOfNumber.INTERNATIONAL, NumberingPlanIndicator.ISDN, digits);
    }
}
