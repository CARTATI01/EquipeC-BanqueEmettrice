package ma.cartati.reconciliation.compensation.service;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

final class CompensationIntegrityCryptography {
    private static final int SHA256_BYTES = 32;
    private final SecretKeySpec key;

    CompensationIntegrityCryptography(String secretBase64) {
        byte[] material = null;
        try {
            material = Base64.getDecoder().decode(secretBase64);
            if (material.length < SHA256_BYTES) {
                throw invalidConfiguration();
            }
            key = new SecretKeySpec(material, "HmacSHA256");
        } catch (IllegalArgumentException failure) {
            throw invalidConfiguration();
        } finally {
            if (material != null) {
                Arrays.fill(material, (byte) 0);
            }
        }
    }

    void verify(CompensationIntegrityDecoder.Evidence evidence) {
        if (evidence.checksumInput() == null || evidence.signatureInput() == null
                || evidence.checksum() == null || evidence.checksum().length != SHA256_BYTES
                || evidence.signature() == null || evidence.signature().length != SHA256_BYTES) {
            throw new InvalidCompensationIntegrity();
        }
        try {
            var checksum = MessageDigest.getInstance("SHA-256").digest(evidence.checksumInput());
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            var signature = mac.doFinal(evidence.signatureInput());
            if (!(MessageDigest.isEqual(checksum, evidence.checksum()) & MessageDigest.isEqual(signature, evidence.signature()))) {
                throw new InvalidCompensationIntegrity();
            }
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Compensation integrity verification unavailable");
        }
    }

    void verifyHttp(byte[] body, String timestamp, String checksum, String signature) {
        try {
            if (!timestamp.endsWith("Z")) {
                throw new InvalidCompensationIntegrity();
            }
            java.time.Instant.parse(timestamp);
            var expectedChecksum = Base64.getDecoder().decode(checksum);
            var expectedSignature = Base64.getDecoder().decode(signature);
            if (expectedChecksum.length != SHA256_BYTES || expectedSignature.length != SHA256_BYTES) {
                throw new InvalidCompensationIntegrity();
            }
            var digest = MessageDigest.getInstance("SHA-256").digest(body);
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            mac.update((timestamp + ".").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            if (!(MessageDigest.isEqual(digest, expectedChecksum)
                    & MessageDigest.isEqual(mac.doFinal(body), expectedSignature))) {
                throw new InvalidCompensationIntegrity();
            }
        } catch (IllegalArgumentException | java.time.format.DateTimeParseException failure) {
            throw new InvalidCompensationIntegrity();
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Compensation integrity verification unavailable");
        }
    }

    private static IllegalStateException invalidConfiguration() {
        return new IllegalStateException("Invalid compensation HMAC configuration");
    }
}
