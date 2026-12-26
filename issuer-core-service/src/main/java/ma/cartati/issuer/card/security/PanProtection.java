package ma.cartati.issuer.card.security;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** In-memory primitives. No storage format or production key provider is defined here. */
public final class PanProtection {
    private static final int TAG_BITS = 128;
    private static final byte[] DOMAIN = "CARTATI/PAN/1".getBytes(StandardCharsets.US_ASCII);
    private final NonceSource nonces;

    public PanProtection(NonceSource nonces) {
        this.nonces = Objects.requireNonNull(nonces, "nonce source");
    }

    public PanCiphertext encrypt(UUID cardId, byte[] canonicalPan, String keyVersion, SecretKey encryptionKey) {
        requireDigits(canonicalPan);
        requireAes256(encryptionKey);
        byte[] context = context(cardId, keyVersion);
        byte[] nonce = nonces.nextNonce(keyVersion);
        if (nonce == null || nonce.length != 12) {
            throw new IllegalStateException("Invalid GCM nonce");
        }
        nonce = nonce.clone();
        try {
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, encryptionKey, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(context);
            return new PanCiphertext(keyVersion, nonce, cipher.doFinal(canonicalPan));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Card encryption failed");
        }
    }

    /** Caller must clear the returned bytes as soon as their authorized use is complete. */
    public byte[] decrypt(UUID cardId, PanCiphertext input, SecretKey encryptionKey) {
        requireAes256(encryptionKey);
        byte[] context = context(cardId, input.keyVersion());
        try {
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, encryptionKey, new GCMParameterSpec(TAG_BITS, input.nonce()));
            cipher.updateAAD(context);
            return cipher.doFinal(input.ciphertextAndTag());
        } catch (GeneralSecurityException failure) {
            throw new IllegalArgumentException("Card data authentication failed");
        }
    }

    public static byte[] fingerprint(byte[] canonicalPan, SecretKey fingerprintKey) {
        requireDigits(canonicalPan);
        if (!"HmacSHA256".equalsIgnoreCase(fingerprintKey.getAlgorithm())) {
            throw new IllegalArgumentException("A dedicated HMAC key is required");
        }
        byte[] encoded = fingerprintKey.getEncoded();
        if (encoded != null && encoded.length < 32) {
            Arrays.fill(encoded, (byte) 0);
            throw new IllegalArgumentException("HMAC key is too short");
        }
        if (encoded != null) {
            Arrays.fill(encoded, (byte) 0);
        }
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(fingerprintKey);
            return mac.doFinal(canonicalPan);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Card fingerprint failed");
        }
    }

    private static byte[] context(UUID cardId, String keyVersion) {
        if (Objects.requireNonNull(keyVersion, "key version").isBlank()) {
            throw new IllegalArgumentException("Invalid key version");
        }
        byte[] version = keyVersion.getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(DOMAIN.length + 16 + version.length).put(DOMAIN)
                .putLong(cardId.getMostSignificantBits()).putLong(cardId.getLeastSignificantBits()).put(version).array();
    }

    private static void requireDigits(byte[] pan) {
        if (pan == null || pan.length == 0) {
            throw new IllegalArgumentException("Invalid canonical card number");
        }
        for (byte digit : pan) {
            if (digit < '0' || digit > '9') {
                throw new IllegalArgumentException("Invalid canonical card number");
            }
        }
    }

    private static void requireAes256(SecretKey key) {
        byte[] encoded = key.getEncoded();
        boolean valid = "AES".equalsIgnoreCase(key.getAlgorithm()) && encoded != null && encoded.length == 32;
        if (encoded != null) {
            Arrays.fill(encoded, (byte) 0);
        }
        if (!valid) {
            throw new IllegalArgumentException("An AES-256 key is required");
        }
    }

    @FunctionalInterface
    public interface NonceSource {
        /** Must allocate a never-reused 96-bit value in the AES key's domain, across restarts and nodes. */
        byte[] nextNonce(String keyVersion);
    }
}
