package ma.cartati.issuer.card.jwe;

import com.nimbusds.jose.crypto.RSADecrypter;
import java.io.IOException;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.regex.Pattern;

/** Loads a fixed key ring at startup. Rotation is a deployment operation. */
public final class JweKeyProvider {
    private static final int MAX_KEY_BYTES = 16 * 1024;
    private static final Pattern KID = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");

    private final Map<String, Entry> keys;
    private final String activeKid;
    private final Clock clock;

    JweKeyProvider(JweProperties properties, Clock clock) {
        this.clock = clock;
        this.activeKid = properties.activeKid();
        if (!validKid(activeKid) || properties.keys() == null || !properties.keys().containsKey(activeKid)) {
            throw invalidConfiguration();
        }
        var loaded = new HashMap<String, Entry>();
        var moduli = new HashSet<java.math.BigInteger>();
        properties.keys().forEach((kid, file) -> {
            if (!validKid(kid) || file == null || file.expiresAt() == null || file.decryptUntil() == null
                    || file.decryptUntil().isBefore(file.expiresAt())) {
                throw invalidConfiguration();
            }
            var entry = load(file);
            if (!moduli.add(entry.publicKey().getModulus())) {
                throw invalidConfiguration();
            }
            loaded.put(kid, entry);
        });
        keys = Map.copyOf(loaded);
        activePublicKey();
    }

    static boolean validKid(String value) {
        return value != null && KID.matcher(value).matches();
    }

    PublicVersion activePublicKey() {
        Entry entry = keys.get(activeKid);
        if (!clock.instant().isBefore(entry.expiresAt())) {
            throw new IllegalStateException("JWE public key unavailable");
        }
        return new PublicVersion(activeKid, entry.publicKey(), entry.expiresAt());
    }

    RSADecrypter decrypter(String kid) {
        Entry entry = keys.get(kid);
        if (entry == null || !clock.instant().isBefore(entry.decryptUntil())) {
            throw new JweRejectedException();
        }
        return new RSADecrypter(entry.privateKey());
    }

    private static Entry load(JweProperties.KeyFile file) {
        var path = file.privateKeyFile();
        if (path == null || !path.isAbsolute() || !Files.isRegularFile(path)) {
            throw invalidConfiguration();
        }
        byte[] encoded = null;
        try (var input = Files.newInputStream(path)) {
            encoded = input.readNBytes(MAX_KEY_BYTES + 1);
            if (encoded.length == 0 || encoded.length > MAX_KEY_BYTES) {
                throw invalidConfiguration();
            }
            var factory = KeyFactory.getInstance("RSA");
            var key = factory.generatePrivate(new PKCS8EncodedKeySpec(encoded));
            if (!(key instanceof RSAPrivateCrtKey rsa) || rsa.getModulus().bitLength() < 2048) {
                throw invalidConfiguration();
            }
            var publicKey = (RSAPublicKey) factory.generatePublic(
                    new RSAPublicKeySpec(rsa.getModulus(), rsa.getPublicExponent()));
            return new Entry(rsa, publicKey, file.expiresAt(), file.decryptUntil());
        } catch (IOException | GeneralSecurityException | SecurityException failure) {
            throw invalidConfiguration();
        } finally {
            if (encoded != null) {
                Arrays.fill(encoded, (byte) 0);
            }
        }
    }

    private static IllegalStateException invalidConfiguration() {
        return new IllegalStateException("Invalid JWE key configuration");
    }

    record PublicVersion(String kid, RSAPublicKey key, Instant expiresAt) {}

    private record Entry(RSAPrivateCrtKey privateKey, RSAPublicKey publicKey, Instant expiresAt, Instant decryptUntil) {
        @Override
        public String toString() { return "JweKey[redacted]"; }
    }
}
