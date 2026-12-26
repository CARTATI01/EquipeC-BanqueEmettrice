package ma.cartati.issuer.card.service;

import java.nio.CharBuffer;
import java.util.Arrays;

public final class PanLuhn {
    private static final int BODY_LENGTH = 15;

    private PanLuhn() {
    }

    public static char checkDigit(CharSequence body) {
        if (!hasAsciiDigits(body, BODY_LENGTH)) {
            throw new IllegalArgumentException("PAN body must contain exactly fifteen ASCII digits");
        }
        return calculateDigit(body);
    }

    public static boolean isValid(CharSequence pan) {
        return hasAsciiDigits(pan, BODY_LENGTH + 1) && calculateDigit(pan) == pan.charAt(BODY_LENGTH);
    }

    public static boolean isValidAscii(byte[] pan) {
        if (pan == null || pan.length != BODY_LENGTH + 1) {
            return false;
        }
        char[] digits = new char[pan.length];
        try {
            for (int index = 0; index < pan.length; index++) {
                digits[index] = (char) Byte.toUnsignedInt(pan[index]);
            }
            return isValid(CharBuffer.wrap(digits));
        } finally {
            Arrays.fill(digits, '\0');
        }
    }

    private static char calculateDigit(CharSequence pan) {
        int sum = 0;
        for (int index = 0; index < BODY_LENGTH; index++) {
            int digit = pan.charAt(index) - '0';
            if (index % 2 == 0) {
                digit *= 2;
                if (digit > 9) {
                    digit -= 9;
                }
            }
            sum += digit;
        }
        return (char) ('0' + (10 - sum % 10) % 10);
    }

    private static boolean hasAsciiDigits(CharSequence value, int length) {
        if (value == null || value.length() != length) {
            return false;
        }
        for (int index = 0; index < length; index++) {
            char digit = value.charAt(index);
            if (digit < '0' || digit > '9') {
                return false;
            }
        }
        return true;
    }
}
