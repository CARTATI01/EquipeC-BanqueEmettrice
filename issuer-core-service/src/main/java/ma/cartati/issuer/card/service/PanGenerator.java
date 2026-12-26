package ma.cartati.issuer.card.service;

import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Objects;
import ma.cartati.issuer.card.config.CardPanProperties;

public final class PanGenerator {
    private final String bin;
    private final SecureRandom random;

    public PanGenerator(CardPanProperties properties, SecureRandom random) {
        this.bin = properties.bin();
        this.random = Objects.requireNonNull(random, "random");
    }

    /** Returns an academic PAN candidate. The caller must establish uniqueness before issuance. */
    public String generateCandidate() {
        byte[] candidate = generateCandidateBytes();
        try {
            return new String(candidate, StandardCharsets.US_ASCII);
        } finally {
            Arrays.fill(candidate, (byte) 0);
        }
    }

    /** The caller owns the returned bytes and must clear them after use. */
    public byte[] generateCandidateBytes() {
        char[] digits = new char[16];
        try {
            bin.getChars(0, bin.length(), digits, 0);
            for (int index = bin.length(); index < 15; index++) {
                digits[index] = (char) ('0' + random.nextInt(10));
            }
            digits[15] = PanLuhn.checkDigit(CharBuffer.wrap(digits, 0, 15));
            byte[] candidate = new byte[16];
            for (int index = 0; index < candidate.length; index++) {
                candidate[index] = (byte) digits[index];
            }
            return candidate;
        } finally {
            Arrays.fill(digits, '\0');
        }
    }
}
