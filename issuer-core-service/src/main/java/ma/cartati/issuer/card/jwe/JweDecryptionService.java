package ma.cartati.issuer.card.jwe;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWEObject;
import java.io.IOException;
import java.text.ParseException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import ma.cartati.issuer.card.security.CardVerificationService;
import org.springframework.beans.factory.ObjectProvider;

/** Internal card verification only. The payment caller owns authentication and replay protection. */
public final class JweDecryptionService {
    static final JWEAlgorithm ALGORITHM = JWEAlgorithm.RSA_OAEP_256;
    static final EncryptionMethod ENCRYPTION = EncryptionMethod.A256GCM;
    private static final int MAX_COMPACT_LENGTH = 4096;
    private static final int MAX_PAYLOAD_LENGTH = 512;
    private static final Pattern COMPACT = Pattern.compile("[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+){4}");
    private static final Set<String> HEADER_FIELDS = Set.of("alg", "enc", "kid");
    private static final JsonMapper HEADER_JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private final JweKeyProvider keys;
    private final ObjectProvider<JweCardPayloadDecoder> decoder;
    private final ObjectProvider<CardVerificationService> verifier;
    private final String issuerBin;

    JweDecryptionService(JweKeyProvider keys, ObjectProvider<JweCardPayloadDecoder> decoder,
            ObjectProvider<CardVerificationService> verifier, String issuerBin) {
        this.keys = keys;
        this.decoder = decoder;
        this.verifier = verifier;
        this.issuerBin = issuerBin;
    }

    public Optional<UUID> verifyCard(String compact, String encryptionKeyId, String bin, String last4) {
        var payloadDecoder = decoder.getIfAvailable();
        var cardVerifier = verifier.getIfAvailable();
        if (payloadDecoder == null || cardVerifier == null) {
            throw new IllegalStateException("JWE card verification unavailable");
        }
        byte[] payload = decrypt(compact, encryptionKeyId);
        try (var card = payloadDecoder.decode(payload)) {
            if (!issuerBin.equals(bin) || last4 == null || !last4.matches("[0-9]{4}")
                    || !matches(card.pan(), 0, bin) || !matches(card.pan(), 12, last4)) {
                throw new JweRejectedException();
            }
            // CardVerificationService uses PanCardResolver and checks the card's expiration and CVV.
            return cardVerifier.verify(card.pan(), card.expiration(), card.cvv());
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    byte[] decrypt(String compact, String encryptionKeyId) {
        if (!JweKeyProvider.validKid(encryptionKeyId) || compact == null
                || compact.length() > MAX_COMPACT_LENGTH || !COMPACT.matcher(compact).matches()) {
            throw new JweRejectedException();
        }
        try {
            String[] parts = compact.split("\\.", -1);
            byte[] headerBytes = null;
            // Reject encodings with non-zero padding bits as well as malformed base64url.
            for (int i = 0; i < parts.length; i++) {
                byte[] decoded = Base64.getUrlDecoder().decode(parts[i]);
                if (!Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(parts[i])) {
                    throw new JweRejectedException();
                }
                if (i == 0) {
                    headerBytes = decoded;
                }
            }
            var header = HEADER_JSON.readTree(headerBytes);
            if (header == null || !header.isObject() || header.size() != HEADER_FIELDS.size()
                    || !header.path("alg").isTextual() || !ALGORITHM.getName().equals(header.path("alg").textValue())
                    || !header.path("enc").isTextual() || !ENCRYPTION.getName().equals(header.path("enc").textValue())
                    || !header.path("kid").isTextual() || !encryptionKeyId.equals(header.path("kid").textValue())) {
                throw new JweRejectedException();
            }
            var message = JWEObject.parse(compact);
            if (message.getIV().decode().length != 12 || message.getAuthTag().decode().length != 16
                    || message.getCipherText().decode().length > MAX_PAYLOAD_LENGTH) {
                throw new JweRejectedException();
            }
            message.decrypt(keys.decrypter(encryptionKeyId));
            return message.getPayload().toBytes();
        } catch (IOException | ParseException | JOSEException | IllegalArgumentException failure) {
            throw new JweRejectedException();
        }
    }

    private static boolean matches(byte[] pan, int start, String value) {
        for (int i = 0; i < value.length(); i++) {
            if (pan[start + i] != value.charAt(i)) {
                return false;
            }
        }
        return true;
    }
}
