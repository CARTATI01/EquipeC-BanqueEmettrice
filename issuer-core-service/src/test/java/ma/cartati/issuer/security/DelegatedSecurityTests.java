package ma.cartati.issuer.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.http.HttpConnectTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import ma.cartati.issuer.IsolatedH2IntegrationTest;
import ma.cartati.issuer.integration.UserServiceClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(properties = {"eureka.client.enabled=false", "issuer.identity.put-enabled=true"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class DelegatedSecurityTests extends IsolatedH2IntegrationTest {

    private static final UUID AGENT = UUID.fromString("a0000000-0000-0000-0000-000000000001");
    private static final UUID CLIENT = UUID.fromString("c0000000-0000-0000-0000-000000000001");
    private static final UUID MISSING = UUID.fromString("c0000000-0000-0000-0000-000000000002");
    private static final String ROUTE = "/api/clients/{id}/identity";
    private static final String KEY = "delegated-test-key";
    // JWT-shaped fixture with a fictional issuer and a deliberately fake signature.
    private static final String FICTIONAL_JWT = "eyJhbGciOiJIUzI1NiJ9.eyJpc3MiOiJmaWN0aW9uYWwtdGVzdCJ9.";
    private static final String FICTIONAL_TIMEOUT = "Bearer " + FICTIONAL_JWT + "connectTimeout";
    private static final List<Call> CALLS = new CopyOnWriteArrayList<>();
    private static final HttpServer USER_SERVICE = startServer();

    @Autowired
    private MockMvc mvc;

    @org.junit.jupiter.api.Test
    void internalLedgerIsClosedPendingServiceAuthentication() throws Exception {
        mvc.perform(get("/api/internal/ledger?businessDate=2026-12-30").header("X-Correlation-ID", "corr"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/internal/ledger?businessDate=2026-12-30").header("X-Correlation-ID", "corr")
                .header(HttpHeaders.AUTHORIZATION, "Bearer agent"))
                .andExpect(status().isUnauthorized());
    }
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private UserServiceClient users;

    @DynamicPropertySource
    static void userService(DynamicPropertyRegistry registry) {
        registry.add("issuer.user-service.base-url",
                () -> "http://127.0.0.1:" + USER_SERVICE.getAddress().getPort());
    }

    @BeforeEach
    void reset() {
        CALLS.clear();
        jdbc.update("DELETE FROM idempotency_records WHERE actor_id = ? AND operation_type = ? AND resource_key = ?",
                AGENT.toString(), "IDENTITY_VERIFICATION_DECISION", CLIENT.toString());
        jdbc.update("DELETE FROM identity_verifications WHERE client_id = ?", CLIENT);
    }

    @AfterAll
    static void stopServer() {
        USER_SERVICE.stop(0);
    }

    @Test
    void authorizedAgentConsultsAndDecidesWithTheOriginalBearerAndTrustedUuid() throws Exception {
        mvc.perform(get(ROUTE, CLIENT).header(HttpHeaders.AUTHORIZATION, "Bearer agent"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UNVERIFIED"));
        assertNoWrites();

        mvc.perform(decision(CLIENT, "agent").header("X-User-Id", MISSING).header("X-User-Role", "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andExpect(jsonPath("$.status").value("VERIFIED"));

        assertThat(CALLS).containsExactly(
                new Call("/api/users/me", "Bearer agent", null, null),
                new Call("/api/users/" + CLIENT, "Bearer agent", null, null),
                new Call("/api/users/me", "Bearer agent", null, null),
                new Call("/api/users/" + CLIENT, "Bearer agent", null, null));
        assertThat(jdbc.queryForObject("SELECT verified_by FROM identity_verifications", UUID.class))
                .isEqualTo(AGENT);
        assertThat(jdbc.queryForObject("SELECT actor_id FROM idempotency_records", String.class))
                .isEqualTo(AGENT.toString());
    }

    @Test
    void rejectsThenApprovesAndReturnsOnlyTheContractFields() throws Exception {
        mvc.perform(put(ROUTE, CLIENT).header(HttpHeaders.AUTHORIZATION, "Bearer agent")
                        .header("Idempotency-Key", KEY).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"REJECTED\"}"))
                .andExpect(status().isOk()).andExpect(identity("REJECTED"));
        mvc.perform(get(ROUTE, CLIENT).header(HttpHeaders.AUTHORIZATION, "Bearer agent"))
                .andExpect(status().isOk()).andExpect(identity("REJECTED"));
        mvc.perform(put(ROUTE, CLIENT).header(HttpHeaders.AUTHORIZATION, "Bearer agent")
                        .header("Idempotency-Key", "subsequent-agent-key").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"VERIFIED\"}"))
                .andExpect(status().isOk()).andExpect(identity("VERIFIED"));
    }

    @Test
    void refusesInvalidTransitionWithoutRecordingTheFailure() throws Exception {
        mvc.perform(decision(CLIENT, "agent")).andExpect(status().isOk());
        mvc.perform(put(ROUTE, CLIENT).header(HttpHeaders.AUTHORIZATION, "Bearer agent")
                        .header("Idempotency-Key", "another-identity-key").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"REJECTED\"}"))
                .andExpect(status().isConflict()).andExpect(error("INVALID_IDENTITY_TRANSITION"));
        assertThat(jdbc.queryForObject("SELECT status FROM identity_verifications", String.class)).isEqualTo("VERIFIED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM idempotency_records", Integer.class)).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"status\":\"UNVERIFIED\"}", "{\"status\":null}", "{}", "{\"status\":\"UNKNOWN\"}"})
    void rejectsInvalidDecisionBody(String body) throws Exception {
        mvc.perform(put(ROUTE, CLIENT).header(HttpHeaders.AUTHORIZATION, "Bearer agent")
                        .header("Idempotency-Key", KEY).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest()).andExpect(error("INVALID_REQUEST"));
        assertNoWrites();
    }

    @Test
    void rejectsMissingOrOutOfRangeIdempotencyKey() throws Exception {
        for (String key : new String[] {null, "a".repeat(15), "a".repeat(129)}) {
            var request = put(ROUTE, CLIENT).header(HttpHeaders.AUTHORIZATION, "Bearer agent")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"VERIFIED\"}");
            if (key != null) {
                request.header("Idempotency-Key", key);
            }
            mvc.perform(request).andExpect(status().isBadRequest()).andExpect(error("INVALID_REQUEST"));
        }
        assertNoWrites();
    }

    @Test
    void rejectsMultipleIdempotencyKeyHeadersBeforeLookingUpTheTarget() throws Exception {
        mvc.perform(decision(CLIENT, "agent").header("Idempotency-Key", "another-identity-key"))
                .andExpect(status().isBadRequest()).andExpect(error("INVALID_REQUEST"));
        assertThat(CALLS).containsExactly(new Call("/api/users/me", "Bearer agent", null, null));
        assertNoWrites();
    }

    @Test
    void rejectsAnUnsupportedAcceptHeaderWith406() throws Exception {
        mvc.perform(get(ROUTE, CLIENT).header(HttpHeaders.AUTHORIZATION, "Bearer agent")
                        .accept(MediaType.APPLICATION_XML))
                .andExpect(status().isNotAcceptable());
        assertThat(CALLS).containsExactly(new Call("/api/users/me", "Bearer agent", null, null));
        assertNoWrites();
    }

    @Test
    void rejectsAnUnsupportedContentTypeWith415() throws Exception {
        mvc.perform(decision(CLIENT, "agent").contentType(MediaType.TEXT_PLAIN))
                .andExpect(status().isUnsupportedMediaType());
        assertThat(CALLS).containsExactly(new Call("/api/users/me", "Bearer agent", null, null));
        assertNoWrites();
    }

    @Test
    void rejectsNonUuidClientId() throws Exception {
        mvc.perform(get(ROUTE, "CLIENT001").header(HttpHeaders.AUTHORIZATION, "Bearer agent"))
                .andExpect(status().isBadRequest()).andExpect(error("INVALID_REQUEST"));
        assertNoWrites();
    }

    @Test
    void replaysAnIdenticalDecisionAndRejectsReuseOfItsKeyForAnotherDecision() throws Exception {
        mvc.perform(decision(CLIENT, "agent")).andExpect(status().isOk()).andExpect(identity("VERIFIED"));
        mvc.perform(decision(CLIENT, "agent")).andExpect(status().isOk()).andExpect(identity("VERIFIED"));
        mvc.perform(put(ROUTE, CLIENT).header(HttpHeaders.AUTHORIZATION, "Bearer agent")
                        .header("Idempotency-Key", KEY).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"REJECTED\"}"))
                .andExpect(status().isConflict()).andExpect(error("IDEMPOTENCY_CONFLICT"));
        assertThat(jdbc.queryForObject("SELECT version FROM identity_verifications", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM idempotency_records", Integer.class)).isEqualTo(1);
    }

    @Test
    void refusesMissingBearerEvenWithSpoofedHeaders() throws Exception {
        mvc.perform(decision(CLIENT, null).header("X-User-Id", AGENT).header("X-User-Role", "AGENT"))
                .andExpect(status().isUnauthorized()).andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
                .andExpect(error("AUTHENTICATION_REQUIRED"));
        assertThat(CALLS).isEmpty();
        assertNoWrites();
    }

    @Test
    void refusesAmbiguousAuthorizationHeadersBeforeCallingUserService() throws Exception {
        mvc.perform(decision(CLIENT, "agent").header(HttpHeaders.AUTHORIZATION, "Bearer client"))
                .andExpect(status().isUnauthorized());
        assertThat(CALLS).isEmpty();
        assertNoWrites();
    }

    @ParameterizedTest
    @CsvSource({"invalid,401", "expired,401", "blocked,403", "restricted,403",
        "client,403", "admin,403", "unavailable,503", "redirect,503", "malformed,503"})
    void refusesRejectedOrUnauthorizedActorsBeforeLookupOrPersistence(String token, int expected) throws Exception {
        mvc.perform(decision(CLIENT, token).header("X-User-Role", "AGENT"))
                .andExpect(status().is(expected))
                .andExpect(error(errorCode(expected)));

        assertThat(CALLS).containsExactly(new Call("/api/users/me", "Bearer " + token, null, null));
        assertNoWrites();
    }

    @ParameterizedTest
    @CsvSource({"agent,200", "invalid,401", "expired,401", "blocked,403",
        "unavailable,503", "malformed,503", "connectTimeout,503"})
    void keepsTheFictionalJwtOutOfLogsExceptionsAndResponses(String scenario, int expected, CapturedOutput output)
            throws Exception {
        String token = FICTIONAL_JWT + scenario;
        String authorization = "Bearer " + token;
        if (expected == 200) {
            assertThat(users.currentUser(token).id()).isEqualTo(AGENT);
        } else {
            var failure = catchThrowableOfType(UserServiceClient.Failure.class, () -> users.currentUser(token));
            assertThat(failure).isNotNull();
            assertThat(failure.status().value()).isEqualTo(expected);
            assertThat(failure.getMessage()).doesNotContain(token, authorization);
            assertThat(failure.getCause()).isNull();
        }
        CALLS.clear();

        var result = mvc.perform(get(ROUTE, CLIENT).header(HttpHeaders.AUTHORIZATION, authorization))
                .andExpect(status().is(expected))
                .andExpect(expected == 200 ? identity("UNVERIFIED") : error(errorCode(expected)))
                .andReturn();
        var response = result.getResponse();
        assertThat(response.getContentAsString()).doesNotContain(token, authorization);
        assertThat(response.getHeaderNames()).doesNotContain(HttpHeaders.AUTHORIZATION);
        for (String name : response.getHeaderNames()) {
            assertThat(response.getHeaders(name)).allSatisfy(value ->
                    assertThat(value).doesNotContain(token, authorization));
        }
        if (result.getResolvedException() != null) {
            assertThat(result.getResolvedException().getMessage()).doesNotContain(token, authorization);
        }
        if (scenario.equals("connectTimeout")) {
            assertThat(CALLS).isEmpty();
        } else {
            assertThat(CALLS).isNotEmpty().allSatisfy(call -> assertThat(call.authorization()).isEqualTo(authorization));
        }
        assertThat(output.getAll()).doesNotContain(token, authorization);
        assertNoWrites();
    }

    @Test
    void missingTargetIsNotAnAuthenticationFailure() throws Exception {
        mvc.perform(decision(MISSING, "agent")).andExpect(status().isNotFound()).andExpect(error("CLIENT_NOT_FOUND"));
        assertThat(CALLS).containsExactly(
                new Call("/api/users/me", "Bearer agent", null, null),
                new Call("/api/users/" + MISSING, "Bearer agent", null, null));
        assertNoWrites();
    }

    @ParameterizedTest
    @CsvSource({"target401,401", "target403,403", "target503,503"})
    void propagatesTargetLookupFailuresWithoutTreatingThemAsANonexistentUser(String token, int expected)
            throws Exception {
        mvc.perform(decision(CLIENT, token)).andExpect(status().is(expected)).andExpect(error(errorCode(expected)));
        assertThat(CALLS).hasSize(2);
        assertNoWrites();
    }

    @Test
    void rejectsAnExistingTargetThatIsNotAClient() throws Exception {
        mvc.perform(decision(CLIENT, "nonClientTarget"))
                .andExpect(status().isBadRequest()).andExpect(error("INVALID_REQUEST"));
        assertThat(CALLS).hasSize(2);
        assertNoWrites();
    }

    @Test
    void keepsSwaggerUnavailableWhenOnlyThePutIsEnabled() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isUnauthorized());
    }

    @Test
    void authenticatesEveryRequestWithoutUsingAnEarlierSuccessfulContext() throws Exception {
        mvc.perform(get(ROUTE, CLIENT).header(HttpHeaders.AUTHORIZATION, "Bearer agent"))
                .andExpect(status().isOk());
        mvc.perform(decision(CLIENT, "expired")).andExpect(status().isUnauthorized());
        mvc.perform(decision(CLIENT, null)).andExpect(status().isUnauthorized());
        assertThat(CALLS).hasSize(3);
        assertNoWrites();
    }

    @Test
    void publishesOnlyHealthAndExplicitlyAuthorizedBusinessRoutes() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(put("/api/accounts").header(HttpHeaders.AUTHORIZATION, "Bearer agent"))
                .andExpect(status().isUnauthorized());
        assertThat(CALLS).isEmpty();
        assertNoWrites();
    }

    private void assertNoWrites() {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM identity_verifications", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM idempotency_records", Integer.class)).isZero();
    }

    private static MockHttpServletRequestBuilder decision(UUID clientId, String token) {
        var request = put(ROUTE, clientId).header("Idempotency-Key", KEY)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"VERIFIED\"}");
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return request;
    }

    private ResultMatcher error(String code) {
        return result -> {
            content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON).match(result);
            var body = json.readTree(result.getResponse().getContentAsByteArray());
            assertThat(body.size()).isEqualTo(3);
            assertThat(body.path("code").asText()).isEqualTo(code);
            assertThat(body.path("message").asText()).isNotBlank();
            assertThat(Instant.parse(body.path("timestamp").asText())).isNotNull();
        };
    }

    private ResultMatcher identity(String status) {
        return result -> {
            content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON).match(result);
            assertThat(json.readTree(result.getResponse().getContentAsByteArray())).isEqualTo(
                    json.readTree("{\"clientId\":\"%s\",\"status\":\"%s\"}".formatted(CLIENT, status)));
        };
    }

    private static String errorCode(int status) {
        return switch (status) {
            case 401 -> "AUTHENTICATION_REQUIRED";
            case 403 -> "ACCESS_DENIED";
            default -> "USER_SERVICE_UNAVAILABLE";
        };
    }

    private static HttpServer startServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                try (exchange) {
                    String path = exchange.getRequestURI().getPath();
                    var headers = exchange.getRequestHeaders();
                    String bearer = headers.getFirst(HttpHeaders.AUTHORIZATION);
                    CALLS.add(new Call(path, bearer, headers.getFirst("X-User-Id"), headers.getFirst("X-User-Role")));
                    boolean me = "/api/users/me".equals(path);
                    boolean fictional = bearer != null && bearer.startsWith("Bearer " + FICTIONAL_JWT);
                    String fixture = fictional ? bearer.replace(FICTIONAL_JWT, "") : bearer == null ? "" : bearer;
                    int code = switch (fixture) {
                        case "Bearer invalid", "Bearer expired" -> 401;
                        case "Bearer blocked", "Bearer restricted" -> 403;
                        case "Bearer unavailable" -> 503;
                        case "Bearer redirect" -> 302;
                        case "Bearer target401" -> me ? 200 : 401;
                        case "Bearer target403" -> me ? 200 : 403;
                        case "Bearer target503" -> me ? 200 : 503;
                        case "Bearer agent", "Bearer client", "Bearer admin", "Bearer malformed" ->
                                me || path.equals("/api/users/" + CLIENT) ? 200 : 404;
                        case "Bearer nonClientTarget" -> 200;
                        default -> 401;
                    };
                    if (code == 302) {
                        exchange.getResponseHeaders().set("Location", "/unexpected");
                    }
                    String role = !me ? ("Bearer nonClientTarget".equals(fixture) ? "ADMIN" : "CLIENT") : switch (fixture) {
                        case "Bearer client" -> "CLIENT";
                        case "Bearer admin" -> "ADMIN";
                        default -> "AGENT";
                    };
                    String body = code == 200 && !"Bearer malformed".equals(fixture)
                            ? "{\"id\":\"%s\",\"role\":\"%s\"}".formatted(me ? AGENT : CLIENT, role)
                            : fictional ? "Simulated upstream detail: Authorization: " + bearer : "{}";
                    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, "application/json");
                    exchange.sendResponseHeaders(code, bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
            });
            server.start();
            return server;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private record Call(String path, String authorization, String userId, String userRole) {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ConnectionTimeoutFixture {
        @Bean
        RestClientCustomizer simulateConnectionTimeout() {
            return builder -> builder.requestInterceptor((request, body, execution) -> {
                if (FICTIONAL_TIMEOUT.equals(request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION))) {
                    throw new HttpConnectTimeoutException("Simulated upstream detail: Authorization: " + FICTIONAL_TIMEOUT);
                }
                return execution.execute(request, body);
            });
        }
    }
}
