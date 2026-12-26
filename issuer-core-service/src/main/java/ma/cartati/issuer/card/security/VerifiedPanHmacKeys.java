package ma.cartati.issuer.card.security;

import java.util.Optional;
import java.util.UUID;
import javax.crypto.SecretKey;

/**
 * Supplies an immutable HMAC key only after verifying its binding to the version
 * against a trusted source shared by all instances.
 */
@FunctionalInterface
public interface VerifiedPanHmacKeys {
    Optional<SecretKey> findVerified(UUID version);
}
