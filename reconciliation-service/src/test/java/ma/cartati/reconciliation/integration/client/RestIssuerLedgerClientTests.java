package ma.cartati.reconciliation.integration.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class RestIssuerLedgerClientTests {
    private static final Instant NOW = Instant.parse("2026-12-30T12:00:00Z");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 30);
    private static final String ROW = """
            {"operationId":" OP-1 ","transactionId":"Tx-A","type":"CAPTURE","direction":"DEBIT",
             "amount":9223372036854775807,"currency":"MAD","createdAt":"2026-12-30T00:00:00Z",
             "transactionStatus":"CAPTUREE"}
            """;
    private final AtomicReference<String> content = new AtomicReference<>("[" + ROW + "]");
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> correlation = new AtomicReference<>();
    private final AtomicReference<String> trace = new AtomicReference<>();
    private final AtomicReference<String> query = new AtomicReference<>();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger status = new AtomicInteger(200);
    private final AtomicInteger delay = new AtomicInteger();
    private HttpServer server;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/internal/ledger", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                correlation.set(exchange.getRequestHeaders().getFirst("X-Correlation-ID"));
                trace.set(exchange.getRequestHeaders().getFirst("traceparent"));
                query.set(exchange.getRequestURI().getRawQuery());
                try {
                    Thread.sleep(delay.get());
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    return;
                }
                byte[] bytes = content.get().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status.get(), bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void signsAndPropagatesTheRequestAndPreservesExactValues() throws Exception {
        var rows = client(3000).read(DAY, "original-correlation", "original-trace");
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.operationId()).isEqualTo(" OP-1 ");
            assertThat(row.transactionId()).isEqualTo("Tx-A");
            assertThat(row.amount()).isEqualTo(Long.MAX_VALUE);
        });
        assertThat(query.get()).isEqualTo("businessDate=2026-12-30");
        assertThat(correlation.get()).isEqualTo("original-correlation");
        assertThat(trace.get()).isEqualTo("original-trace");
        var token = SignedJWT.parse(authorization.get().substring("Bearer ".length()));
        assertThat(token.verify(new MACVerifier(new byte[32]))).isTrue();
        var claims = token.getJWTClaimsSet();
        assertThat(claims.getIssuer()).isEqualTo("cartati-reconciliation");
        assertThat(claims.getSubject()).isEqualTo("reconciliation-service");
        assertThat(claims.getAudience()).containsExactly("issuer-core-service");
        assertThat(claims.getStringClaim("role")).isEqualTo("ROLE_RECONCILIATION");
        assertThat(claims.getStringClaim("token_type")).isEqualTo("SERVICE");
        assertThat(claims.getExpirationTime().toInstant()).isEqualTo(NOW.plusSeconds(300));
    }

    @Test
    void distinguishesEmptyLedgerFromInvalidContentAndUnavailableIssuer() {
        var client = client(3000);
        content.set("[]");
        assertThat(client.read(DAY, "correlation", null)).isEmpty();
        for (String invalid : java.util.List.of("{}", "[null]", "[" + ROW.replace("9223372036854775807", "1.1") + "]",
                "[" + ROW.replace("2026-12-30T00:00:00Z", "2026-12-31T00:00:00Z") + "]")) {
            content.set(invalid);
            assertThatThrownBy(() -> client.read(DAY, "correlation", null)).isInstanceOf(IssuerLedgerReader.Unavailable.class);
        }
        int before = calls.get();
        status.set(503);
        assertThatThrownBy(() -> client.read(DAY, "correlation", null)).isInstanceOf(IssuerLedgerReader.Unavailable.class);
        assertThat(calls.get() - before).isEqualTo(2);
        status.set(401);
        assertThatThrownBy(() -> client.read(DAY, "correlation", null)).isInstanceOf(IssuerLedgerReader.Unavailable.class);
        assertThat(calls.get() - before).isEqualTo(3);
    }

    @Test
    void timeoutAndMissingSecretFailClosed() {
        delay.set(500);
        assertThatThrownBy(() -> client(100).read(DAY, "correlation", null))
                .isInstanceOf(IssuerLedgerReader.Unavailable.class);
        var unconfigured = client(3000, "");
        assertThatThrownBy(() -> unconfigured.read(DAY, "correlation", null))
                .isInstanceOf(IssuerLedgerReader.Unavailable.class);
    }

    private RestIssuerLedgerClient client(int millis) {
        return client(millis, Base64.getEncoder().encodeToString(new byte[32]));
    }

    private RestIssuerLedgerClient client(int millis, String secret) {
        return new RestIssuerLedgerClient(RestClient.builder(), new ObjectMapper().findAndRegisterModules(),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()), Duration.ofSeconds(2),
                Duration.ofMillis(millis), secret, Clock.fixed(NOW, ZoneOffset.UTC));
    }
}
