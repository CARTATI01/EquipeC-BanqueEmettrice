package ma.cartati.issuer.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import ma.cartati.issuer.payment.controller.PaymentAuthorizationController.SwitchPrincipal;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

final class SwitchJwtAuthenticationFilter extends OncePerRequestFilter {
    private static final Pattern BEARER = Pattern.compile("(?i:Bearer) +([A-Za-z0-9._-]+)");
    private final RequestMatcher routes;
    private final SwitchJwtTokenValidator validator;
    private final SecurityErrorResponse errors;

    SwitchJwtAuthenticationFilter(RequestMatcher routes, SwitchJwtTokenValidator validator, SecurityErrorResponse errors) {
        this.routes = routes;
        this.validator = validator;
        this.errors = errors;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !routes.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var headers = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
        var bearer = BEARER.matcher(headers.size() == 1 ? headers.getFirst() : "");
        var result = bearer.matches() ? validator.validate(bearer.group(1)) : SwitchJwtTokenValidator.Result.INVALID;
        if (result != SwitchJwtTokenValidator.Result.ACCEPTED) {
            errors.write(response, result == SwitchJwtTokenValidator.Result.FORBIDDEN
                    ? HttpStatus.FORBIDDEN : HttpStatus.UNAUTHORIZED);
            return;
        }
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                new SwitchPrincipal(SwitchJwtTokenValidator.SWITCH), null,
                List.of(new SimpleGrantedAuthority(SwitchJwtTokenValidator.ROLE))));
        SecurityContextHolder.setContext(context);
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
