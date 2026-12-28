package ma.cartati.issuer.card.security;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import ma.cartati.issuer.card.entity.CardPanFingerprint;
import ma.cartati.issuer.card.entity.CardPanProtection;
import ma.cartati.issuer.card.service.PanLuhn;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Internal preparation only. Call and persist the result in the same issuance transaction. */
public class PanCryptography {

    private final JdbcTemplate jdbc;
    private final KeyMaterial keys;
    private final UUID expectedGeneration;
    private final PanProtection crypto;

    PanCryptography(JdbcTemplate jdbc, KeyMaterial keys, UUID expectedGeneration, PanProtection crypto) {
        this.jdbc = jdbc;
        this.keys = keys;
        this.expectedGeneration = expectedGeneration;
        this.crypto = crypto;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void requireIssuanceAdmission() {
        lockPolicy();
        try {
            jdbc.queryForList("SELECT public.require_open_pan_issuance(?)", expectedGeneration);
        } catch (DataAccessException failure) {
            throw new IllegalStateException("Card PAN issuance unavailable");
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public byte[] decryptForReveal(UUID requestId, UUID clientId, UUID cardId) {
        lockPolicy();
        var encrypted = jdbc.queryForObject("SELECT * FROM public.read_reveal_pan(?, ?)", (row, index) -> {
            if (row.getInt("format_version") != 1) {
                throw new IllegalStateException("Card details unavailable");
            }
            return new PanCiphertext(row.getString("aes_key_id"), row.getBytes("nonce"),
                    row.getBytes("ciphertext_and_tag"));
        }, requestId, clientId);
        byte[] material = keys.read(UUID.fromString(encrypted.keyVersion()), "aes");
        try {
            return crypto.decrypt(cardId, encrypted, PanKeyFiles.key(material, "AES"));
        } finally {
            wipe(material);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ProtectedPan prepare(UUID cardId, byte[] pan) {
        if (!PanLuhn.isValidAscii(pan)) {
            throw new IllegalArgumentException("Invalid candidate PAN");
        }

        Policy policy = lockPolicy();
        byte[] aes = null;
        byte[] primary = null;
        byte[] secondary = null;
        try {
            aes = keys.read(policy.aes(), "aes");
            primary = keys.read(policy.primary(), "hmac");
            if (policy.secondary() != null) {
                secondary = keys.read(policy.secondary(), "hmac");
            }
            if (MessageDigest.isEqual(aes, primary) || (secondary != null
                    && (MessageDigest.isEqual(aes, secondary) || MessageDigest.isEqual(primary, secondary)))) {
                throw new IllegalStateException("Card keys must be independent");
            }

            var protection = new CardPanProtection(cardId, crypto.encrypt(cardId, pan, policy.aes().toString(),
                    PanKeyFiles.key(aes, "AES")));
            var fingerprints = new ArrayList<CardPanFingerprint>(2);
            fingerprints.add(fingerprint(cardId, pan, policy.primary(), primary));
            if (secondary != null) {
                fingerprints.add(fingerprint(cardId, pan, policy.secondary(), secondary));
            }
            return new ProtectedPan(protection, List.copyOf(fingerprints));
        } finally {
            wipe(aes);
            wipe(primary);
            wipe(secondary);
        }
    }

    private Policy lockPolicy() {
        try {
            var policies = jdbc.query("SELECT * FROM public.lock_pan_crypto_policy()", (row, index) -> new Policy(
                    row.getObject("generation", UUID.class), row.getObject("aes_key_id", UUID.class),
                    row.getObject("hmac_primary_id", UUID.class), row.getObject("hmac_secondary_id", UUID.class)));
            if (policies.size() == 1 && expectedGeneration.equals(policies.getFirst().generation())) {
                return policies.getFirst();
            }
        } catch (DataAccessException failure) {
            throw new IllegalStateException("Card cryptographic policy unavailable");
        }
        throw new IllegalStateException("Card cryptographic policy unavailable or incompatible");
    }

    private static CardPanFingerprint fingerprint(UUID cardId, byte[] pan, UUID version, byte[] material) {
        return new CardPanFingerprint(cardId, version.toString(),
                PanProtection.fingerprint(pan, PanKeyFiles.key(material, "HmacSHA256")));
    }

    private static void wipe(byte[] data) {
        if (data != null) {
            Arrays.fill(data, (byte) 0);
        }
    }

    public record ProtectedPan(CardPanProtection protection, List<CardPanFingerprint> fingerprints) {
        @Override
        public String toString() {
            return "ProtectedPan[redacted]";
        }
    }

    private record Policy(UUID generation, UUID aes, UUID primary, UUID secondary) {
    }

    @FunctionalInterface
    interface KeyMaterial {
        byte[] read(UUID version, String usage);
    }
}
