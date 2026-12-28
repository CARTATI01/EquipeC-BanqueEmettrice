package ma.cartati.issuer.integration;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@Component
public class UserServiceClient {

    private static final Set<String> ROLES = Set.of("CLIENT", "AGENT", "ADMIN");

    private final RestClient client;
    private final boolean tls;
    private boolean isolatedHttpReauthentication;

    @Value("${issuer.card.reveal.allow-isolated-http:false}")
    void setIsolatedHttpReauthentication(boolean allowed) {
        isolatedHttpReauthentication = allowed;
    }

    public UserServiceClient(RestClient.Builder builder,
            @Value("${issuer.user-service.base-url}") URI baseUrl,
            @Value("${issuer.user-service.connect-timeout}") Duration connectTimeout,
            @Value("${issuer.user-service.read-timeout}") Duration readTimeout) {
        if (!("http".equalsIgnoreCase(baseUrl.getScheme()) || "https".equalsIgnoreCase(baseUrl.getScheme()))
                || baseUrl.getHost() == null || baseUrl.getUserInfo() != null
                || baseUrl.getQuery() != null || baseUrl.getFragment() != null) {
            throw new IllegalArgumentException("Invalid User Service base URL");
        }
        if (connectTimeout.isZero() || connectTimeout.isNegative()
                || readTimeout.isZero() || readTimeout.isNegative()) {
            throw new IllegalArgumentException("User Service timeouts must be positive");
        }
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .proxy(HttpClient.Builder.NO_PROXY)
                .build());
        factory.setReadTimeout(readTimeout);
        tls = "https".equalsIgnoreCase(baseUrl.getScheme());
        client = builder.baseUrl(baseUrl.toString()).requestFactory(factory).build();
    }

    /** Confirms a fresh login without returning credentials or the newly issued token to the caller. */
    public void confirmClientLogin(UUID expectedClient, String currentBearer, char[] password) {
        try {
            if (!tls && !isolatedHttpReauthentication) {
                throw new Failure(HttpStatus.SERVICE_UNAVAILABLE);
            }
            UserProfile current = currentUser(currentBearer);
            requireActiveClient(expectedClient, current);
            if (current.phoneNumber() == null || current.phoneNumber().isBlank()) {
                throw new Failure(HttpStatus.SERVICE_UNAVAILABLE);
            }
            LoginToken token = client.post().uri("/api/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(new LoginCredentials(current.phoneNumber(), password))
                    .exchange((request, response) -> switch (response.getStatusCode().value()) {
                        case 200 -> response.bodyTo(LoginToken.class);
                        case 202, 400, 401, 403, 423 -> throw new Failure(HttpStatus.FORBIDDEN);
                        default -> throw new Failure(HttpStatus.SERVICE_UNAVAILABLE);
                    });
            if (token == null || token.accessToken() == null || token.accessToken().isBlank()) {
                throw new Failure(HttpStatus.SERVICE_UNAVAILABLE);
            }
            requireActiveClient(expectedClient, currentUser(token.accessToken()));
        } catch (RestClientException failure) {
            throw new Failure(HttpStatus.SERVICE_UNAVAILABLE);
        } finally {
            if (password != null) {
                Arrays.fill(password, '\0');
            }
        }
    }

    private static void requireActiveClient(UUID expectedClient, UserProfile profile) {
        if (!profile.id().equals(expectedClient) || !"CLIENT".equals(profile.role())
                || !"ACTIVE".equals(profile.status())) {
            throw new Failure(HttpStatus.FORBIDDEN);
        }
    }

    private record LoginCredentials(String phoneNumber, char[] password) {
        @Override
        public String toString() {
            return "LoginCredentials[redacted]";
        }
    }

    private record LoginToken(String accessToken) {
        @Override
        public String toString() {
            return "LoginToken[redacted]";
        }
    }

    public UserProfile currentUser(String bearer) {
        return get(bearer, "/api/users/me");
    }

    public Optional<UserProfile> findUser(String bearer, UUID id) {
        try {
            UserProfile profile = get(bearer, "/api/users/{id}", id);
            if (!id.equals(profile.id())) {
                throw new Failure(HttpStatus.SERVICE_UNAVAILABLE);
            }
            return Optional.of(profile);
        } catch (Failure failure) {
            if (failure.status() == HttpStatus.NOT_FOUND) {
                return Optional.empty();
            }
            throw failure;
        }
    }

    private UserProfile get(String bearer, String path, Object... variables) {
        try {
            UserProfile profile = client.get().uri(path, variables)
                    .headers(headers -> headers.setBearerAuth(bearer))
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                        throw switch (response.getStatusCode().value()) {
                            case 401 -> new Failure(HttpStatus.UNAUTHORIZED);
                            case 403 -> new Failure(HttpStatus.FORBIDDEN);
                            case 404 -> new Failure(HttpStatus.NOT_FOUND);
                            default -> new Failure(HttpStatus.SERVICE_UNAVAILABLE);
                        };
                    })
                    .body(UserProfile.class);
            if (profile == null || profile.id() == null || profile.role() == null || !ROLES.contains(profile.role())) {
                throw new Failure(HttpStatus.SERVICE_UNAVAILABLE);
            }
            return profile;
        } catch (RestClientException failure) {
            throw new Failure(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    public record UserProfile(UUID id, String role, String status, String phoneNumber) {
        public UserProfile(UUID id, String role, String status) {
            this(id, role, status, null);
        }

        public UserProfile(UUID id, String role) {
            this(id, role, null, null);
        }

        @Override
        public String toString() {
            return "UserProfile[redacted]";
        }
    }

    public static final class Failure extends ResponseStatusException {
        private Failure(HttpStatus status) {
            super(status, "User Service: " + status.getReasonPhrase());
        }

        public HttpStatus status() {
            return HttpStatus.valueOf(getStatusCode().value());
        }
    }
}
