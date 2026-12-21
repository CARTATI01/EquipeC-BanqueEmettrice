package ma.cartati.issuer.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import ma.cartati.issuer.integration.UserServiceClient;
import ma.cartati.issuer.integration.UserServiceClient.UserProfile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

final class DelegatedBearerFilter extends OncePerRequestFilter {

    private static final Pattern BEARER = Pattern.compile("(?i:Bearer) +([A-Za-z0-9._~+/\\-]+=*)");

    private final RequestMatcher routes;
    private final UserServiceClient users;
    private final SecurityErrorResponse errors;

    DelegatedBearerFilter(RequestMatcher routes, UserServiceClient users, SecurityErrorResponse errors) {
        this.routes = routes;
        this.users = users;
        this.errors = errors;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !routes.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        List<String> headers = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
        if (headers.size() != 1) {
            errors.write(response, HttpStatus.UNAUTHORIZED);
            return;
        }
        var matcher = BEARER.matcher(headers.getFirst());
        if (!matcher.matches()) {
            errors.write(response, HttpStatus.UNAUTHORIZED);
            return;
        }
        String bearer = matcher.group(1);
        UserProfile actor;
        try {
            actor = users.currentUser(bearer);
        } catch (UserServiceClient.Failure failure) {
            errors.write(response, failure.status() == HttpStatus.NOT_FOUND
                    ? HttpStatus.SERVICE_UNAVAILABLE : failure.status());
            return;
        }
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(actor, bearer,
                List.of(new SimpleGrantedAuthority("ROLE_" + actor.role()))));
        SecurityContextHolder.setContext(context);
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
