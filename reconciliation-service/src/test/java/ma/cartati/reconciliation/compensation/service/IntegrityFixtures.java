package ma.cartati.reconciliation.compensation.service;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import ma.cartati.reconciliation.compensation.dto.CompensationImportRequest;
import ma.cartati.reconciliation.compensation.service.CompensationIntegrityDecoder.Evidence;
import ma.cartati.reconciliation.compensation.service.CompensationIntegrityDecoder.Totals;

/** Fixture encoding only. It has no role in the B-C wire contract. */
public final class IntegrityFixtures {
    private static final byte[] KEY = new SecureRandom().generateSeed(32);

    private IntegrityFixtures() {}

    public static String secret() { return Base64.getEncoder().encodeToString(KEY); }

    public static Evidence evidence(CompensationImportRequest content, long count, Map<String, Totals> totals) {
        try {
            var raw = content.toString().getBytes(StandardCharsets.UTF_8);
            var signed = (content + "\n" + count + "\n" + new TreeMap<>(totals)).getBytes(StandardCharsets.UTF_8);
            var digest = MessageDigest.getInstance("SHA-256").digest(raw);
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(KEY, "HmacSHA256"));
            return new Evidence(content, raw, digest, signed, mac.doFinal(signed), count, totals);
        } catch (GeneralSecurityException failure) {
            throw new AssertionError("Integrity fixture unavailable", failure);
        }
    }

    public static Map<String, Totals> captures(long cents) {
        return Map.of("MAD", new Totals(BigInteger.valueOf(cents), BigInteger.ZERO));
    }

    public static String checksum(byte[] raw) throws GeneralSecurityException {
        return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(raw));
    }

    public static String signature(String timestamp, byte[] raw) throws GeneralSecurityException {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(KEY, "HmacSHA256"));
        mac.update((timestamp + ".").getBytes(StandardCharsets.US_ASCII));
        return Base64.getEncoder().encodeToString(mac.doFinal(raw));
    }
}
