package ma.cartati.issuer.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.text.ParseException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

final class ReconciliationBearerFilter extends OncePerRequestFilter {
    private static final Pattern BEARER = Pattern.compile("(?i:Bearer) +([A-Za-z0-9._-]+)");
    private final RequestMatcher route;
    private final SecurityErrorResponse errors;
    private final MACVerifier verifier;

    ReconciliationBearerFilter(RequestMatcher route, SecurityErrorResponse errors, String secret) {
        this.route = route;
        this.errors = errors;
        this.verifier = createVerifier(secret);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !route.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var values = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
        if (values.size() != 1 || values.getFirst().length() > 8192) {
            errors.write(response, HttpStatus.UNAUTHORIZED);
            return;
        }
        var match = BEARER.matcher(values.getFirst());
        if (!match.matches()) {
            errors.write(response, HttpStatus.UNAUTHORIZED);
            return;
        }
        if (verifier == null) {
            errors.write(response, HttpStatus.SERVICE_UNAVAILABLE);
            return;
        }
        var failure = validate(match.group(1));
        if (failure != null) {
            errors.write(response, failure);
            return;
        }
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated("reconciliation-service", null,
                List.of(new SimpleGrantedAuthority("ROLE_RECONCILIATION"))));
        SecurityContextHolder.setContext(context);
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private HttpStatus validate(String bearer) {
        try {
            var jwt = SignedJWT.parse(bearer);
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm()) || !jwt.verify(verifier)) {
                return HttpStatus.UNAUTHORIZED;
            }
            var claims = jwt.getJWTClaimsSet();
            Instant now = Instant.now();
            var expiry = claims.getExpirationTime();
            var notBefore = claims.getNotBeforeTime();
            if (expiry == null || !now.isBefore(expiry.toInstant())
                    || (notBefore != null && now.isBefore(notBefore.toInstant()))) {
                return HttpStatus.UNAUTHORIZED;
            }
            return "cartati-reconciliation".equals(claims.getIssuer())
                    && "reconciliation-service".equals(claims.getSubject())
                    && List.of("issuer-core-service").equals(claims.getAudience())
                    && "ROLE_RECONCILIATION".equals(claims.getStringClaim("role"))
                    && "SERVICE".equals(claims.getStringClaim("token_type"))
                    ? null : HttpStatus.FORBIDDEN;
        } catch (ParseException | JOSEException | IllegalArgumentException failure) {
            return HttpStatus.UNAUTHORIZED;
        }
    }

    private static MACVerifier createVerifier(String secret) {
        byte[] key = null;
        try {
            key = Base64.getDecoder().decode(secret);
            return key.length < 32 ? null : new MACVerifier(key.clone());
        } catch (IllegalArgumentException | JOSEException failure) {
            return null;
        } finally {
            if (key != null) {
                Arrays.fill(key, (byte) 0);
            }
        }
    }
}
