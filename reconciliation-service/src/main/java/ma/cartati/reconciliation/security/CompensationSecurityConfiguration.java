package ma.cartati.reconciliation.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Collections;
import java.util.regex.Pattern;
import ma.cartati.reconciliation.compensation.controller.CompensationImportController;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
public class CompensationSecurityConfiguration implements WebMvcConfigurer {
    private static final Pattern BEARER = Pattern.compile("(?i:Bearer) +([A-Za-z0-9._~+/\\-]+=*)");
    private final ObjectProvider<CompensationSwitchAuthenticator> authenticator;

    public CompensationSecurityConfiguration(ObjectProvider<CompensationSwitchAuthenticator> authenticator) {
        this.authenticator = authenticator;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                if (handler instanceof HandlerMethod method
                        && CompensationImportController.class.isAssignableFrom(method.getBeanType())) {
                    authorize(request);
                }
                return true;
            }
        });
    }

    private void authorize(HttpServletRequest request) {
        var values = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
        if (values.size() != 1) {
            throw new Unauthenticated();
        }
        var matcher = BEARER.matcher(values.getFirst());
        if (!matcher.matches()) {
            throw new Unauthenticated();
        }
        CompensationSwitchAuthenticator.Result result;
        try {
            var adapter = authenticator.getIfAvailable();
            result = adapter == null ? null : adapter.authenticate(matcher.group(1));
        } catch (RuntimeException failure) {
            throw new Unavailable();
        }
        if (result == null) {
            throw new Unavailable();
        }
        switch (result) {
            case INVALID -> throw new Unauthenticated();
            case FORBIDDEN -> throw new Forbidden();
            case AUTHORIZED -> { }
        }
    }

    @ResponseStatus(HttpStatus.UNAUTHORIZED)
    public static final class Unauthenticated extends RuntimeException {}
    @ResponseStatus(HttpStatus.FORBIDDEN)
    public static final class Forbidden extends RuntimeException {}
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public static final class Unavailable extends RuntimeException {}
}
