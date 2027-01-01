package ma.cartati.reconciliation.integration.client;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class IssuerLedgerClientTests {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 30);
    private static final String ROW = """
            {"operationId":"RF1","transactionId":"TX1","fundingSourceId":"S1",
             "type":"REFUND","direction":"CREDIT","amount":123,"currency":"MAD",
             "createdAt":"2026-12-30T12:00:00Z","transactionStatus":"CAPTUREE"}
            """;
    private final AtomicInteger calls = new AtomicInteger();
    private HttpServer server;
    private volatile String body = "[]";
    private volatile int status = 200;
    private volatile boolean delay;
    private IssuerLedgerClient client;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/internal/ledger", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                if (delay) {
                    try { Thread.sleep(500); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                }
                var headers = exchange.getRequestHeaders();
                boolean valid = "GET".equals(exchange.getRequestMethod())
                        && ("businessDate=" + DAY).equals(exchange.getRequestURI().getQuery())
                        && "test-service".equals(headers.getFirst("X-Test-Identity"))
                        && "corr-1".equals(headers.getFirst("X-Correlation-ID"));
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(valid ? status : 400, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        client = create(Duration.ofSeconds(3));
    }

    private IssuerLedgerClient create(Duration timeout) {
        return new IssuerLedgerClient(RestClient.builder(), new ObjectMapper(),
                Optional.of(headers -> headers.set("X-Test-Identity", "test-service")),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                Optional.of(Duration.ofSeconds(2)), Optional.of(timeout), true);
    }

    @AfterEach
    void stop() { server.stop(0); }

    @Test
    void sendsDayAndCorrelationAndConvertsExactCents() {
        assertThat(client.read(DAY, "corr-1", null)).isEmpty();
        body = "[" + ROW + "]";
        var refund = client.read(DAY, "corr-1", null).getFirst();
        assertThat(refund.getAmount()).isEqualByComparingTo("1.23");
        assertThat(refund.getOperationId()).isEqualTo("RF1");
        assertThat(refund.getTransactionId()).isEqualTo("TX1");
    }

    @Test
    void rejectsEntireResponseIfSecondRowIsInvalid() {
        for (String invalid : new String[]{"null", ROW.replace("123", "1.23"),
                ROW.replace("S1", ""), ROW.replace("REFUND", "DEPOSIT"), ROW.replace("CREDIT", "DEBIT")}) {
            body = "[" + ROW + "," + invalid + "]";
            assertThatThrownBy(() -> client.read(DAY, "corr-1", null))
                    .isInstanceOf(IssuerLedgerClient.Failure.class).hasMessage("INVALID_RESPONSE");
        }
    }

    @Test
    void errorsNeverBecomeEmptyResultsOrExposeBodies() {
        body = "private-test-diagnostic";
        for (int code : new int[]{401, 403, 404, 409, 503}) {
            status = code;
            assertThatThrownBy(() -> client.read(DAY, "corr-1", null))
                    .isInstanceOf(IssuerLedgerClient.Failure.class).hasNoCause()
                    .hasMessage(code == 503 ? "UNAVAILABLE" : code == 401 || code == 403
                            ? "ACCESS_DENIED" : "REQUEST_REJECTED");
        }
        assertThat(calls.get()).isEqualTo(5);
    }

    @Test
    void timeoutIsAnAvailabilityFailure() {
        delay = true;
        var impatient = create(Duration.ofMillis(100));
        assertThatThrownBy(() -> impatient.read(DAY, "corr-1", null))
                .isInstanceOf(IssuerLedgerClient.Failure.class).hasMessage("UNAVAILABLE");
    }

    @Test
    void missingIdentityStopsBeforeNetworkAccess() {
        var disabled = new IssuerLedgerClient(RestClient.builder(), new ObjectMapper(), Optional.empty(),
                "http://127.0.0.1:" + server.getAddress().getPort(),
                Optional.of(Duration.ofSeconds(1)), Optional.of(Duration.ofSeconds(1)), true);
        assertThatThrownBy(() -> disabled.read(DAY, "corr-1", null)).hasMessage("NOT_CONFIGURED");
        assertThat(calls.get()).isZero();
    }
}
