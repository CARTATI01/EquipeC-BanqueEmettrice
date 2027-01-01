package ma.cartati.reconciliation.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Collections;
import java.util.regex.Pattern;
import ma.cartati.reconciliation.audit.controller.ReconciliationAuditController;
import ma.cartati.reconciliation.compensation.controller.CompensationImportController;
import ma.cartati.reconciliation.integration.client.BatchAdminUserService;
import ma.cartati.reconciliation.discrepancy.controller.DiscrepancyController;
import ma.cartati.reconciliation.report.controller.ReconciliationReportController;
import ma.cartati.reconciliation.reconciliation.controller.ReconciliationBatchController;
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
    public static final String BATCH_ACTOR = "reconciliation.adminId";
    public static final String AUDIT_BEARER = "reconciliation.auditBearer";
    private static final Pattern BEARER = Pattern.compile("(?i:Bearer) +([A-Za-z0-9._~+/\\-]+=*)");
    private final ObjectProvider<CompensationSwitchAuthenticator> authenticator;
    private final ObjectProvider<BatchAdminUserService> users;

    public CompensationSecurityConfiguration(ObjectProvider<CompensationSwitchAuthenticator> authenticator,
            ObjectProvider<BatchAdminUserService> users) {
        this.authenticator = authenticator;
        this.users = users;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                if (handler instanceof HandlerMethod method) {
                    if (CompensationImportController.class.isAssignableFrom(method.getBeanType())) {
                        authorize(bearer(request));
                    } else if (ReconciliationAuditController.class.isAssignableFrom(method.getBeanType())) {
                        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
                        request.setAttribute(AUDIT_BEARER, bearer(request));
                    } else if (ReconciliationBatchController.class.isAssignableFrom(method.getBeanType())
                            || ReconciliationReportController.class.isAssignableFrom(method.getBeanType())
                            || DiscrepancyController.class.isAssignableFrom(method.getBeanType())) {
                        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
                        var token = bearer(request);
                        var client = users.getIfUnique();
                        if (client == null) {
                            throw new Unavailable();
                        }
                        request.setAttribute(BATCH_ACTOR, client.requireAdmin(token));
                    }
                }
                return true;
            }
        });
    }

    private String bearer(HttpServletRequest request) {
        var values = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
        if (values.size() != 1) {
            throw new Unauthenticated();
        }
        var matcher = BEARER.matcher(values.getFirst());
        if (!matcher.matches()) {
            throw new Unauthenticated();
        }
        return matcher.group(1);
    }

    private void authorize(String bearer) {
        CompensationSwitchAuthenticator.Result result;
        try {
            var adapter = authenticator.getIfAvailable();
            result = adapter == null ? null : adapter.authenticate(bearer);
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
