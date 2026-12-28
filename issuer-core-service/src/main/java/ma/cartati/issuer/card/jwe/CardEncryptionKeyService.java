package ma.cartati.issuer.card.jwe;

import com.nimbusds.jose.jwk.RSAKey;
import java.time.Clock;
import java.time.Duration;

public final class CardEncryptionKeyService {
    private static final Duration MAX_CACHE = Duration.ofMinutes(5);
    private final JweKeyProvider keys;
    private final Clock clock;

    CardEncryptionKeyService(JweKeyProvider keys, Clock clock) {
        this.keys = keys;
        this.clock = clock;
    }

    public CardEncryptionKeyResponse current() {
        var version = keys.activePublicKey();
        var jwk = new RSAKey.Builder(version.key()).keyID(version.kid()).build();
        return new CardEncryptionKeyResponse(version.kid(), JweDecryptionService.ALGORITHM.getName(),
                JweDecryptionService.ENCRYPTION.getName(),
                new CardEncryptionKeyResponse.PublicJwk("RSA", jwk.getModulus().toString(),
                        jwk.getPublicExponent().toString(), version.kid()), version.expiresAt());
    }

    Duration cacheDuration(CardEncryptionKeyResponse response) {
        Duration remaining = Duration.between(clock.instant(), response.expiresAt());
        if (remaining.isNegative()) {
            return Duration.ZERO;
        }
        return remaining.compareTo(MAX_CACHE) > 0 ? MAX_CACHE : remaining;
    }
}
