package ma.cartati.reconciliation.integration.client;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import ma.cartati.reconciliation.integration.dto.IssuerLedgerEntry;
import ma.cartati.reconciliation.reconciliation.entity.LedgerSnapshot;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class IssuerLedgerClient {
    private final RestClient client;
    private final ObjectReader json;
    private final Optional<LedgerServiceAuthentication> identity;

    public IssuerLedgerClient(RestClient.Builder builder, ObjectMapper mapper,
            Optional<LedgerServiceAuthentication> identity,
            @Value("${reconciliation.ledger.base-url:}") String url,
            @Value("${reconciliation.ledger.connect-timeout:}") Optional<Duration> connect,
            @Value("${reconciliation.ledger.read-timeout:}") Optional<Duration> read,
            @Value("${reconciliation.ledger.allow-isolated-http:false}") boolean isolated) {
        this.identity = identity;
        json = mapper.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        if (url.isBlank() && connect.isEmpty() && read.isEmpty()) {
            client = null;
            return;
        }
        URI base = URI.create(url);
        if (base.getHost() == null || base.getUserInfo() != null || base.getQuery() != null
                || base.getFragment() != null || (!"https".equalsIgnoreCase(base.getScheme())
                && !(isolated && "http".equalsIgnoreCase(base.getScheme())))) {
            throw new IllegalArgumentException("Invalid ledger service URL");
        }
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(timeout(connect)).followRedirects(HttpClient.Redirect.NEVER)
                .proxy(HttpClient.Builder.NO_PROXY).build());
        factory.setReadTimeout(timeout(read));
        client = builder.baseUrl(base.toString()).requestFactory(factory).build();
    }

    private static Duration timeout(Optional<Duration> duration) {
        return duration.filter(value -> value.toMillis() > 0)
                .orElseThrow(() -> new IllegalArgumentException("Explicit positive ledger timeout required"));
    }

    public List<LedgerSnapshot> read(LocalDate day, String correlationId, String traceparent) {
        if (client == null || identity.isEmpty()) throw new Failure(Reason.NOT_CONFIGURED);
        if (day == null || !header(correlationId) || (traceparent != null && !header(traceparent))) {
            throw new IllegalArgumentException("Invalid ledger request");
        }
        try {
            return client.get().uri(uri -> uri.path("/api/internal/ledger")
                            .queryParam("businessDate", day).build())
                    .accept(MediaType.APPLICATION_JSON)
                    .headers(headers -> {
                        identity.orElseThrow().apply(headers);
                        headers.set("X-Correlation-ID", correlationId);
                        if (traceparent != null) headers.set("traceparent", traceparent);
                    })
                    .exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        if (status != 200) throw new Failure(switch (status) {
                            case 401, 403 -> Reason.ACCESS_DENIED;
                            case 400, 404, 409 -> Reason.REQUEST_REJECTED;
                            default -> Reason.UNAVAILABLE;
                        });
                        var media = response.getHeaders().getContentType();
                        if (media == null || !MediaType.APPLICATION_JSON.isCompatibleWith(media)) {
                            throw new Failure(Reason.INVALID_RESPONSE);
                        }
                        return decode(response.getBody());
                    });
        } catch (Failure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            // Do not propagate HTTP diagnostics or exception causes containing the exchange.
            throw new Failure(Reason.UNAVAILABLE);
        }
    }

    private static boolean header(String text) {
        return text != null && !text.isBlank() && text.chars().noneMatch(Character::isISOControl);
    }

    private List<LedgerSnapshot> decode(java.io.InputStream body) throws java.io.IOException {
        try {
            JsonNode array = json.readTree(body);
            if (array == null || !array.isArray()) throw new Failure(Reason.INVALID_RESPONSE);
            var result = new ArrayList<LedgerSnapshot>();
            for (var row : array) result.add(IssuerLedgerEntry.parse(row).snapshot());
            return List.copyOf(result);
        } catch (com.fasterxml.jackson.core.JsonProcessingException | RuntimeException invalid) {
            throw new Failure(Reason.INVALID_RESPONSE);
        }
    }

    public enum Reason { NOT_CONFIGURED, ACCESS_DENIED, REQUEST_REJECTED, INVALID_RESPONSE, UNAVAILABLE }

    public static final class Failure extends RuntimeException {
        private final Reason reason;
        private Failure(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }
        public Reason reason() { return reason; }
    }
}
