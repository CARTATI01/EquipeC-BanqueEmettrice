package ma.cartati.reconciliation.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.SignedJWT;
import java.text.ParseException;
import java.time.Clock;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

final class Hs256CompensationSwitchAuthenticator implements CompensationSwitchAuthenticator {
    private static final List<String> EXPECTED_AUDIENCE = List.of("reconciliation-service");
    private static final int MAX_TOKEN_LENGTH = 8192;

    private final MACVerifier verifier;
    private final String issuer;
    private final String subject;
    private final Clock clock;

    Hs256CompensationSwitchAuthenticator(String secretBase64, String issuer, String subject, Clock clock) {
        if (issuer.isBlank() || subject.isBlank()) {
            throw invalidConfiguration();
        }
        this.verifier = verifier(secretBase64);
        this.issuer = issuer;
        this.subject = subject;
        this.clock = clock;
    }

    @Override
    public Result authenticate(String bearer) {
        if (bearer == null || bearer.length() > MAX_TOKEN_LENGTH) {
            return Result.INVALID;
        }
        try {
            var jwt = SignedJWT.parse(bearer);
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm()) || !jwt.verify(verifier)) {
                return Result.INVALID;
            }
            var claims = jwt.getJWTClaimsSet();
            var expiration = claims.getExpirationTime();
            var notBefore = claims.getNotBeforeTime();
            var now = clock.instant();
            if (expiration == null || !now.isBefore(expiration.toInstant())
                    || (notBefore != null && now.isBefore(notBefore.toInstant()))) {
                return Result.INVALID;
            }
            var tokenIssuer = claims.getStringClaim("iss");
            var tokenSubject = claims.getStringClaim("sub");
            var audience = claims.getAudience();
            var role = claims.getStringClaim("role");
            var tokenType = claims.getStringClaim("token_type");
            if (tokenIssuer == null || tokenSubject == null || audience == null || audience.isEmpty()
                    || role == null || tokenType == null) {
                return Result.INVALID;
            }
            return issuer.equals(tokenIssuer) && subject.equals(tokenSubject) && EXPECTED_AUDIENCE.equals(audience)
                    && "ROLE_SWITCH".equals(role) && "SERVICE".equals(tokenType)
                    ? Result.AUTHORIZED : Result.FORBIDDEN;
        } catch (JOSEException | ParseException | IllegalArgumentException failure) {
            return Result.INVALID;
        }
    }

    private static MACVerifier verifier(String secretBase64) {
        byte[] key = null;
        try {
            key = Base64.getDecoder().decode(secretBase64);
            if (key.length < 32) {
                throw invalidConfiguration();
            }
            return new MACVerifier(key.clone());
        } catch (JOSEException | IllegalArgumentException failure) {
            throw invalidConfiguration();
        } finally {
            if (key != null) {
                Arrays.fill(key, (byte) 0);
            }
        }
    }

    private static IllegalStateException invalidConfiguration() {
        return new IllegalStateException("Incomplete or invalid Switch JWT configuration");
    }
}
