package ma.cartati.reconciliation.integration.client;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import ma.cartati.reconciliation.integration.dto.IssuerLedgerEntry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
class RestIssuerLedgerClient implements IssuerLedgerReader {
    private final RestClient client;
    private final MACSigner signer;
    private final ObjectMapper json;
    private final Clock clock;

    @Autowired
    RestIssuerLedgerClient(RestClient.Builder builder, ObjectMapper json,
            @Value("${reconciliation.issuer-ledger.base-url:http://localhost:8082}") URI base,
            @Value("${reconciliation.issuer-ledger.connect-timeout:2s}") Duration connect,
            @Value("${reconciliation.issuer-ledger.read-timeout:3s}") Duration read,
            @Value("${RECONCILIATION_LEDGER_JWT_SECRET:}") String secret) {
        this(builder, json, base, connect, read, secret, Clock.systemUTC());
    }

    RestIssuerLedgerClient(RestClient.Builder builder, ObjectMapper json, URI base,
            Duration connect, Duration read, String secret, Clock clock) {
        if (base.getHost() == null || base.getUserInfo() != null || base.getQuery() != null || base.getFragment() != null
                || !List.of("http", "https").contains(base.getScheme()) || connect.isNegative() || connect.isZero()
                || read.isNegative() || read.isZero()) {
            throw new IllegalArgumentException("Invalid issuer ledger configuration");
        }
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(connect).followRedirects(HttpClient.Redirect.NEVER)
                .proxy(HttpClient.Builder.NO_PROXY).build());
        factory.setReadTimeout(read);
        this.client = builder.baseUrl(base.toString()).requestFactory(factory).build();
        this.signer = createSigner(secret);
        this.json = json;
        this.clock = clock;
    }

    @Override
    public List<IssuerLedgerEntry> read(LocalDate businessDate, String correlationId, String traceparent) {
        if (businessDate == null || !validHeader(correlationId) || (traceparent != null && !validHeader(traceparent))) {
            throw new IllegalArgumentException("Invalid ledger request");
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                return request(businessDate, correlationId, traceparent);
            } catch (ResourceAccessException | Retryable failure) {
                if (attempt == 1) {
                    throw new Unavailable();
                }
            } catch (RestClientException failure) {
                throw new Unavailable();
            }
        }
        throw new Unavailable();
    }

    private List<IssuerLedgerEntry> request(LocalDate day, String correlationId, String traceparent) {
        return client.get().uri(builder -> builder.path("/api/internal/ledger").queryParam("businessDate", day).build())
                .accept(MediaType.APPLICATION_JSON)
                .headers(headers -> {
                    headers.setBearerAuth(token());
                    headers.set("X-Correlation-ID", correlationId);
                    if (traceparent != null) {
                        headers.set("traceparent", traceparent);
                    }
                })
                .exchange((request, response) -> {
                    int status = response.getStatusCode().value();
                    if (status == 502 || status == 503 || status == 504) {
                        throw new Retryable();
                    }
                    var contentType = response.getHeaders().getContentType();
                    if (status != 200 || contentType == null || !MediaType.APPLICATION_JSON.isCompatibleWith(contentType)) {
                        throw new Unavailable();
                    }
                    return decode(day, response.getBody());
                });
    }

    private List<IssuerLedgerEntry> decode(LocalDate day, java.io.InputStream body) {
        try {
            var root = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
            if (root == null || !root.isArray()) {
                throw new Unavailable();
            }
            var rows = new ArrayList<IssuerLedgerEntry>();
            for (var node : root) {
                if (!node.isObject() || !node.path("amount").isIntegralNumber() || !node.path("amount").canConvertToLong()
                        || !node.path("operationId").isTextual() || !node.path("transactionId").isTextual()
                        || !node.path("currency").isTextual() || !node.path("createdAt").isTextual()
                        || !node.path("type").isTextual() || !node.path("direction").isTextual()
                        || !node.path("transactionStatus").isTextual()) {
                    throw new Unavailable();
                }
                var row = json.treeToValue(node, IssuerLedgerEntry.class);
                if (row.operationId().isBlank() || row.transactionId().isBlank() || row.amount() < 0
                        || row.currency().length() != 3 || row.type() == null || row.transactionStatus() == null
                        || row.direction() != (row.type() == IssuerLedgerEntry.Type.CAPTURE
                            ? IssuerLedgerEntry.Direction.DEBIT : IssuerLedgerEntry.Direction.CREDIT)
                        || row.createdAt() == null || !day.equals(row.createdAt().atOffset(ZoneOffset.UTC).toLocalDate())) {
                    throw new Unavailable();
                }
                rows.add(row);
            }
            return List.copyOf(rows);
        } catch (IOException | IllegalArgumentException failure) {
            throw new Unavailable();
        }
    }

    private String token() {
        if (signer == null) {
            throw new Unavailable();
        }
        var now = clock.instant();
        var claims = new JWTClaimsSet.Builder().issuer("cartati-reconciliation").subject("reconciliation-service")
                .audience("issuer-core-service").claim("role", "ROLE_RECONCILIATION").claim("token_type", "SERVICE")
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(300))).build();
        var token = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        try {
            token.sign(signer);
            return token.serialize();
        } catch (JOSEException failure) {
            throw new Unavailable();
        }
    }

    private static MACSigner createSigner(String secret) {
        byte[] key = null;
        try {
            key = Base64.getDecoder().decode(secret);
            return key.length < 32 ? null : new MACSigner(key.clone());
        } catch (IllegalArgumentException | JOSEException failure) {
            return null;
        } finally {
            if (key != null) {
                Arrays.fill(key, (byte) 0);
            }
        }
    }

    private static boolean validHeader(String value) {
        return value != null && !value.isBlank() && value.indexOf(',') < 0
                && value.codePoints().noneMatch(Character::isISOControl);
    }

    private static final class Retryable extends RuntimeException {}
}
