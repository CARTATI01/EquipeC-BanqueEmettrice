package ma.cartati.issuer.integration;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.RestClient;

class UserServiceReauthenticationTests {
    @Test
    void confirmsOnlyTheSameActiveClientAndRejectsActivationAndFailedLogin() throws IOException {
        UUID actor = UUID.randomUUID();
        var loginStatus = new AtomicInteger(200);
        var calls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/users/me", exchange -> {
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            UUID id = "Bearer different-fictitious-token".equals(authorization) ? new UUID(0, 0) : actor;
            respond(exchange, 200, """
                    {"id":"%s","role":"CLIENT","status":"ACTIVE","phoneNumber":"0600000000"}
                    """.formatted(id));
        });
        server.createContext("/api/auth/login", exchange -> {
            int attempt = calls.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            String token = attempt == 2 ? "different-fictitious-token" : "fresh-fictitious-token";
            respond(exchange, loginStatus.get(), "{\"accessToken\":\"" + token + "\"}");
        });
        server.start();
        try {
            var client = new UserServiceClient(RestClient.builder(),
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                    Duration.ofSeconds(2), Duration.ofSeconds(2));
            char[] password = "fictitious".toCharArray();
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(UserServiceClient.Failure.class,
                    () -> client.confirmClientLogin(actor, "existing-session", password)).status());
            assertEquals(0, calls.get());
            assertArrayEquals(new char[password.length], password);

            client.setIsolatedHttpReauthentication(true);
            client.confirmClientLogin(actor, "existing-session", "fictitious".toCharArray());
            assertDenied(client, actor);
            for (int status : new int[]{202, 401, 403, 423}) {
                loginStatus.set(status);
                assertDenied(client, actor);
            }
        } finally {
            server.stop(0);
        }
    }

    private static void assertDenied(UserServiceClient client, UUID actor) {
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(UserServiceClient.Failure.class,
                () -> client.confirmClientLogin(actor, "existing-session", "fictitious".toCharArray())).status());
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws IOException {
        try (exchange) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
