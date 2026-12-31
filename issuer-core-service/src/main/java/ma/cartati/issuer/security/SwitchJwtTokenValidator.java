package ma.cartati.issuer.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

final class SwitchJwtTokenValidator {
    static final String SWITCH = "transaction-routing-service";
    static final String ROLE = "ROLE_SWITCH";
    private static final int MAX_SECONDS = 300;
    private final MACVerifier verifier;
    private final Clock clock;

    enum Result { ACCEPTED, INVALID, FORBIDDEN }

    SwitchJwtTokenValidator(String secret, String encoding, Clock clock) {
        this.clock = clock;
        if (secret == null || secret.isBlank()) {
            verifier = null;
            return;
        }
        try {
            byte[] key = switch (encoding) {
                case "UTF-8" -> secret.getBytes(StandardCharsets.UTF_8);
                case "BASE64" -> Base64.getDecoder().decode(secret);
                default -> throw new IllegalArgumentException();
            };
            verifier = new MACVerifier(key);
        } catch (JOSEException | IllegalArgumentException invalid) {
            throw new IllegalStateException("Invalid Switch HS256 key configuration (minimum 256 bits)");
        }
    }

    Result validate(String compact) {
        if (verifier == null) {
            return Result.INVALID;
        }
        try {
            var token = SignedJWT.parse(compact);
            if (!JWSAlgorithm.HS256.equals(token.getHeader().getAlgorithm()) || !token.verify(verifier)) {
                return Result.INVALID;
            }
            var claims = token.getJWTClaimsSet();
            Instant now = clock.instant();
            var expiry = claims.getExpirationTime();
            var start = claims.getNotBeforeTime();
            if (expiry == null || !expiry.toInstant().isAfter(now)
                    || (start != null && start.toInstant().isAfter(now))) {
                return Result.INVALID;
            }
            if (!"SERVICE".equals(claims.getClaim("token_type")) || !ROLE.equals(claims.getClaim("role"))
                    || !SWITCH.equals(claims.getSubject()) || !"cartati-switch".equals(claims.getIssuer())
                    || !List.of("issuer-core-service").equals(claims.getAudience())) {
                return Result.FORBIDDEN;
            }
            var issued = claims.getIssueTime();
            Instant from = issued == null ? now : issued.toInstant();
            if (from.isAfter(now) || expiry.toInstant().isAfter(from.plusSeconds(MAX_SECONDS))) {
                return Result.INVALID;
            }
            return Result.ACCEPTED;
        } catch (ParseException | JOSEException | IllegalArgumentException | IllegalStateException invalid) {
            return Result.INVALID;
        }
    }
}
