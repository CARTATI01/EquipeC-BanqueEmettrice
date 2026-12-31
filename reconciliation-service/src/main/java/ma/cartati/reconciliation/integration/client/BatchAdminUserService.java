package ma.cartati.reconciliation.integration.client;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;
import ma.cartati.reconciliation.security.CompensationSecurityConfiguration.Forbidden;
import ma.cartati.reconciliation.security.CompensationSecurityConfiguration.Unauthenticated;
import ma.cartati.reconciliation.security.CompensationSecurityConfiguration.Unavailable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class BatchAdminUserService {
    private final RestClient client;

    public BatchAdminUserService(RestClient.Builder builder,
            @Value("${reconciliation.user-service.base-url:http://localhost:8081}") URI base,
            @Value("${reconciliation.user-service.connect-timeout:2s}") Duration connectTimeout,
            @Value("${reconciliation.user-service.read-timeout:3s}") Duration readTimeout) {
        if (base.getHost() == null || base.getUserInfo() != null || base.getQuery() != null || base.getFragment() != null
                || !("http".equalsIgnoreCase(base.getScheme()) || "https".equalsIgnoreCase(base.getScheme()))) {
            throw new IllegalArgumentException("Invalid User Service URL");
        }
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(connectTimeout).followRedirects(HttpClient.Redirect.NEVER)
                .proxy(HttpClient.Builder.NO_PROXY).build());
        factory.setReadTimeout(readTimeout);
        client = builder.baseUrl(base.toString()).requestFactory(factory).build();
    }

    public UUID requireAdmin(String token) {
        try {
            var profile = client.get().uri("/api/users/me").headers(headers -> headers.setBearerAuth(token))
                    .retrieve().onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                        throw switch (response.getStatusCode().value()) {
                            case 401 -> new Unauthenticated();
                            case 403 -> new Forbidden();
                            default -> new Unavailable();
                        };
                    }).body(Profile.class);
            if (profile == null || profile.id() == null || profile.role() == null || profile.status() == null) {
                throw new Unavailable();
            }
            if (!"ADMIN".equals(profile.role()) || !"ACTIVE".equals(profile.status())) {
                throw new Forbidden();
            }
            return profile.id();
        } catch (RestClientException failure) {
            throw new Unavailable();
        }
    }

    private record Profile(UUID id, String role, String status) {}
}
