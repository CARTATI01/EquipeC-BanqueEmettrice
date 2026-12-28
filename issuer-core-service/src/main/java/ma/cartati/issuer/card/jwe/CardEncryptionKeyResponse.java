package ma.cartati.issuer.card.jwe;

import java.time.Instant;

public record CardEncryptionKeyResponse(
        String keyId, String algorithm, String encryption, PublicJwk publicKey, Instant expiresAt) {

    public record PublicJwk(String kty, String n, String e, String kid) {}
}
