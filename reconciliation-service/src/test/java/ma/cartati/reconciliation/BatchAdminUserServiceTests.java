package ma.cartati.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import ma.cartati.reconciliation.integration.client.BatchAdminUserService;
import ma.cartati.reconciliation.security.CompensationSecurityConfiguration.*;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class BatchAdminUserServiceTests {
    @Test
    void delegatesBearerAndAcceptsOnlyAnActiveAdmin() throws Exception {
        UUID id = UUID.randomUUID();
        var role = new AtomicReference<>("ADMIN");
        var state = new AtomicReference<>("ACTIVE");
        var status = new AtomicInteger(200);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/users/me", exchange -> {
            try (exchange) {
                if (!"Bearer fictional".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                byte[] body = """
                        {"id":"%s","role":"%s","status":"%s"}
                        """.formatted(id, role.get(), state.get()).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status.get(), body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var users = new BatchAdminUserService(RestClient.builder(),
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                    Duration.ofSeconds(10), Duration.ofSeconds(10));
            assertThat(users.requireAdmin("fictional")).isEqualTo(id);
            role.set("CLIENT");
            assertThatThrownBy(() -> users.requireAdmin("fictional")).isInstanceOf(Forbidden.class);
            role.set("ADMIN");
            state.set("BLOCKED");
            assertThatThrownBy(() -> users.requireAdmin("fictional")).isInstanceOf(Forbidden.class);
            assertThatThrownBy(() -> users.requireAdmin("invalid")).isInstanceOf(Unauthenticated.class);
            status.set(503);
            assertThatThrownBy(() -> users.requireAdmin("fictional")).isInstanceOf(Unavailable.class);
        } finally {
            server.stop(0);
        }
    }
}
