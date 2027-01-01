package ma.cartati.issuer.payment.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.StreamSupport;
import ma.cartati.issuer.payment.enums.PaymentDecisionReason;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import ma.cartati.issuer.payment.service.PaymentAuthorizationService;
import ma.cartati.issuer.payment.dto.response.DecisionResponse;
import ma.cartati.issuer.payment.enums.PaymentStatus;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import ma.cartati.issuer.IsolatedH2IntegrationTest;
import java.time.LocalDate;
import java.time.ZoneId;
import ma.cartati.issuer.limit.enums.LimitPeriod;
import ma.cartati.issuer.payment.service.PaymentAuthorizationService.BusinessCalendar;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "eureka.client.enabled=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PaymentAuthorizationSecurityTests extends IsolatedH2IntegrationTest {
    @Autowired private MockMvc mvc;
    @MockitoBean private PaymentAuthorizationService service;
    @MockitoBean private ma.cartati.issuer.payment.service.PaymentCaptureService captures;
    @MockitoBean private ma.cartati.issuer.payment.service.PaymentRefundService refunds;
    @MockitoBean private ma.cartati.issuer.payment.service.PaymentReversalService reversals;
    private static final String KEY = UUID.randomUUID().toString() + UUID.randomUUID();

    @DynamicPropertySource
    static void switchKey(DynamicPropertyRegistry properties) {
        properties.add("JWT_SECRET", () -> KEY);
        properties.add("issuer.switch.jwt.encoding", () -> "UTF-8");
    }

    private JWTClaimsSet.Builder claims() {
        var now = Instant.now();
        return new JWTClaimsSet.Builder().subject("transaction-routing-service").issuer("cartati-switch")
                .audience("issuer-core-service").claim("role", "ROLE_SWITCH").claim("token_type", "SERVICE")
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(300)));
    }

    private String bearer(JWTClaimsSet.Builder claims, JWSAlgorithm algorithm, String key) throws Exception {
        var token = new SignedJWT(new JWSHeader(algorithm), claims.build());
        token.sign(new MACSigner(key));
        return "Bearer " + token.serialize();
    }

    @Test
    void swaggerPaymentDefinitionsMatchTheSwitchContract() throws Exception {
        var reference = contract();
        try (var input = getClass().getResourceAsStream("/openapi/payments.yaml")) {
            var published = new YAMLMapper().readTree(input);
            assertThat(published.at("/info/version")).isEqualTo(reference.at("/info/version"));
            assertThat(published.path("paths").size()).isEqualTo(5);
            assertThat(published.findValues("otp")).filteredOn(JsonNode::isTextual)
                    .extracting(JsonNode::asText).containsExactly("******");
            assertThat(published.findValues("encryptedCardData")).filteredOn(JsonNode::isTextual)
                    .extracting(JsonNode::asText).containsOnly("<JWE masque>");
            removeExamples(reference);
            removeExamples(published);
            published.path("paths").fields().forEachRemaining(path ->
                    assertThat(path.getValue()).as(path.getKey()).isEqualTo(reference.path("paths").path(path.getKey())));
            published.path("components").fields().forEachRemaining(group ->
                    group.getValue().fields().forEachRemaining(item ->
                            assertThat(item.getValue()).as(item.getKey())
                                    .isEqualTo(reference.path("components").path(group.getKey()).path(item.getKey()))));
        }
    }

    private static void removeExamples(JsonNode node) {
        if (node instanceof com.fasterxml.jackson.databind.node.ObjectNode object) {
            object.remove(List.of("example", "examples"));
        }
        node.forEach(PaymentAuthorizationSecurityTests::removeExamples);
    }

    @Test
    void contractCoversAllIssuerDecisions() throws Exception {
        var decision = contract().at("/components/schemas/Decision");
        assertThat(strings(decision.path("required"))).containsExactlyInAnyOrder("transactionId", "status");
        assertThat(strings(decision.at("/properties/status/enum")))
                .containsExactlyInAnyOrderElementsOf(java.util.Arrays.stream(PaymentStatus.values()).map(Enum::name).toList());
        assertThat(strings(decision.at("/properties/reason/enum")))
                .containsAll(java.util.Arrays.stream(PaymentDecisionReason.values()).map(Enum::name).toList());
    }

    private static JsonNode contract() throws Exception {
        Path module = Path.of(System.getProperty("basedir", ".")).toAbsolutePath().normalize();
        Path directory = java.nio.file.Files.isDirectory(module.resolve("contracts")) ? module : module.getParent();
        Path yaml = directory.resolve("contracts/equipe-c-external-openapi-0.2.1-draft.yaml");
        assertThat(yaml).isRegularFile();
        return new YAMLMapper().readTree(yaml.toFile());
    }

    private static List<String> strings(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false).map(JsonNode::asText).toList();
    }

    @ParameterizedTest
    @CsvSource({
        "/api/authorizations,Authorization,AUTORISEE",
        "/api/authorizations/{transactionId}/otp,Otp,AUTORISEE",
        "/api/transactions/{transactionId}/capture,Capture,CAPTUREE",
        "/api/transactions/{transactionId}/reversal,Reversal,ANNULEE",
        "/api/transactions/{transactionId}/refunds,Refund,REMBOURSEE"
    })
    void signedSwitchExamplesMatchIssuerContract(String path, String schema, PaymentStatus expected) throws Exception {
        var spec = contract();
        var operation = spec.path("paths").path(path).path("post");
        var payload = operation.at("/requestBody/content/application~1json");
        assertThat(payload.at("/schema/$ref").asText()).isEqualTo("#/components/schemas/" + schema);
        assertThat(operation.at("/security/0/IssuerbearerAuth").isArray()).isTrue();
        assertThat(operation.at("/responses/200/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/Decision");
        var body = payload.required("example");
        var requestSchema = spec.at("/components/schemas/" + schema);
        for (String field : strings(requestSchema.path("required"))) {
            assertThat(body.hasNonNull(field)).as("required field %s", field).isTrue();
        }
        String id = body.path("transactionId").asText("TXN-2026-000001");
        String actor = "transaction-routing-service";
        String key = "switch-contract-" + schema;
        var decision = new DecisionResponse(id, expected,
                expected == PaymentStatus.ANNULEE ? PaymentDecisionReason.ISSUER_TIMEOUT : null, null);
        switch (schema) {
            case "Authorization" -> when(service.authorize(argThat(r -> r.transactionId().equals(id)
                    && r.amount() == body.get("amount").longValue()), eq(actor), eq(key), any())).thenReturn(decision);
            case "Otp" -> when(service.confirmOtp(eq(id), any(), eq(actor), eq(key), any())).thenReturn(decision);
            case "Capture" -> when(captures.capture(eq(id), argThat(r -> r.operationId().equals(body.get("operationId").asText())
                    && r.amount() == body.get("amount").longValue()), eq(actor), eq(key), any())).thenReturn(decision);
            case "Reversal" -> when(reversals.reverse(eq(id), argThat(r -> r.operationId().equals(body.get("operationId").asText())
                    && r.reason().name().equals(body.get("reason").asText())), eq(actor), eq(key), any())).thenReturn(decision);
            case "Refund" -> when(refunds.refund(eq(id), argThat(r -> r.refundId().equals(body.get("refundId").asText())
                    && r.amount() == body.get("amount").longValue()), eq(actor), eq(key))).thenReturn(decision);
            default -> throw new AssertionError("Unexpected operation");
        }
        String uri = path.replace("{transactionId}", id);
        var response = mvc.perform(post(uri).contentType("application/json").content(body.toString())
                .header("Authorization", bearer(claims(), JWSAlgorithm.HS256, KEY))
                .header("X-Correlation-ID", "contract-test").header("Idempotency-Key", key))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        var json = new ObjectMapper().readTree(response.getContentAsByteArray());
        assertThat(json.path("transactionId").asText()).isEqualTo(id);
        assertThat(json.path("status").asText()).isEqualTo(expected.name());
        var fields = spec.at("/components/schemas/Decision/properties");
        json.fieldNames().forEachRemaining(field -> assertThat(fields.has(field)).isTrue());
        if (decision.reason() != null) {
            assertThat(json.path("reason").asText()).isEqualTo(decision.reason().name());
        }
    }

    @Test
    void refundRequiresAuthenticatedSwitchAndForwardsOriginalIdentifiers() throws Exception {
        String path = "/api/transactions/tx-cfl84/refunds";
        String body = """
                {"refundId":"op-cfl84","amount":15001,"currency":"MAD"}
                """;
        var token = bearer(claims(), JWSAlgorithm.HS256, KEY);
        assertThat(mvc.perform(post(path).contentType("application/json").content(body))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(post(path).contentType("application/json").content(body)
                .header("Authorization", token).header("Idempotency-Key", "refund-cfl84-key"))
                .andReturn().getResponse().getStatus()).isEqualTo(400);
        verifyNoInteractions(refunds);
        var input = new ma.cartati.issuer.payment.dto.request.RefundRequest("op-cfl84", 15001, "MAD");
        when(refunds.refund("tx-cfl84", input, "transaction-routing-service", "refund-cfl84-key"))
                .thenReturn(new DecisionResponse("tx-cfl84", PaymentStatus.CAPTUREE, null, null));
        var response = mvc.perform(post(path).contentType("application/json").content(body)
                .header("Authorization", token).header("Idempotency-Key", "refund-cfl84-key")
                .header("X-Correlation-ID", "correlation-cfl84")).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsString()).contains("tx-cfl84", "CAPTUREE");
        verify(refunds).refund("tx-cfl84", input, "transaction-routing-service", "refund-cfl84-key");
    }

    @Test
    void authenticatedSwitchCanCaptureWithRequiredHeaders() throws Exception {
        String path = "/api/transactions/test-tx/capture";
        String body = """
                {"operationId":"capture-1","amount":100,"currency":"MAD"}
                """;
        var token = bearer(claims(), JWSAlgorithm.HS256, KEY);
        when(captures.capture(eq("test-tx"), any(), eq("transaction-routing-service"), eq("request-00000001"), any()))
                .thenReturn(new DecisionResponse("test-tx", PaymentStatus.CAPTUREE, null, "test-code"));
        assertThat(mvc.perform(post(path).contentType("application/json").content(body))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(post(path).contentType("application/json").content(body).header("Authorization", token))
                .andReturn().getResponse().getStatus()).isEqualTo(400);
        var result = mvc.perform(post(path).contentType("application/json").content(body).header("Authorization", token)
                .header("X-Correlation-ID", "test-correlation").header("Idempotency-Key", "request-00000001"))
                .andReturn().getResponse();
        assertThat(result.getStatus()).isEqualTo(200);
        assertThat(result.getContentAsString()).contains("CAPTUREE", "test-tx");
    }

    @Test
    void switchReachesAuthorizationWithVerifiedIdentity() throws Exception {
        when(service.authorize(any(), eq("transaction-routing-service"), eq("request-00000001"), any()))
                .thenReturn(new DecisionResponse("test-tx", PaymentStatus.AUTORISEE, null, "test-code"));
        var result = mvc.perform(post("/api/authorizations").contentType("application/json")
                .header("Authorization", bearer(claims(), JWSAlgorithm.HS256, KEY))
                .header("X-Correlation-ID", "test-correlation").header("Idempotency-Key", "request-00000001")
                .content("""
                        {"transactionId":"test-tx","amount":100,"currency":"MAD","merchantId":"shop",
                         "channel":"MOBILE_WALLET","cardReference":"00000000-0000-4000-8000-000000000001"}
                        """)).andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        verify(service).authorize(any(), eq("transaction-routing-service"), eq("request-00000001"), any());
    }

    @Test
    void rejectsUserAndIncorrectSwitchClaimsBeforeReadingBody() throws Exception {
        for (var invalid : java.util.List.of(claims().claim("role", "ROLE_CLIENT").claim("token_type", "USER"),
                claims().claim("token_type", "USER"), claims().claim("role", "ROLE_ADMIN"),
                claims().issuer("other"), claims().subject("other"), claims().audience("other"),
                claims().claim("token_type", null))) {
            var result = mvc.perform(post("/api/authorizations")
                    .header("Authorization", bearer(invalid, JWSAlgorithm.HS256, KEY))).andReturn();
            assertThat(result.getResponse().getStatus()).isEqualTo(403);
            assertThat(result.getHandler()).isNull();
        }
        verifyNoInteractions(service);
    }

    @Test
    void rejectsInvalidSignaturesDatesAndDuplicateHeaders() throws Exception {
        for (String invalid : java.util.List.of("Bearer malformed",
                bearer(claims(), JWSAlgorithm.HS256, KEY + "different"),
                bearer(claims(), JWSAlgorithm.HS512, KEY),
                bearer(claims().expirationTime(null), JWSAlgorithm.HS256, KEY),
                bearer(claims().expirationTime(Date.from(Instant.now().minusSeconds(1))), JWSAlgorithm.HS256, KEY),
                bearer(claims().expirationTime(Date.from(Instant.now().plusSeconds(600))), JWSAlgorithm.HS256, KEY),
                bearer(claims().notBeforeTime(Date.from(Instant.now().plusSeconds(60))), JWSAlgorithm.HS256, KEY))) {
            assertThat(mvc.perform(post("/api/authorizations").header("Authorization", invalid))
                    .andReturn().getResponse().getStatus()).isEqualTo(401);
        }
        String valid = bearer(claims(), JWSAlgorithm.HS256, KEY);
        assertThat(mvc.perform(post("/api/authorizations").header("Authorization", valid, valid))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
        verifyNoInteractions(service);
    }

    @Test
    void switchRoutesRejectSignedUserTokens() throws Exception {
        var user = bearer(claims().claim("role", "ROLE_CLIENT").claim("token_type", "USER"),
                JWSAlgorithm.HS256, KEY);
        for (var request : java.util.List.of(get("/api/card-encryption-keys/current"),
                post("/api/authorizations/id/otp"),
                post("/api/transactions/id/capture"), post("/api/transactions/id/reversal"),
                post("/api/transactions/id/refunds"))) {
            assertThat(mvc.perform(request.header("Authorization", user))
                    .andReturn().getResponse().getStatus()).isEqualTo(403);
        }
    }

    @Test
    void configuredPeriodsChangeAtMidnightInCasablanca(@Autowired BusinessCalendar calendar) {
        var zone = ZoneId.of("Africa/Casablanca");
        var first = LocalDate.of(2026, 12, 1);
        var midnight = first.atStartOfDay(zone).toInstant();
        for (var period : LimitPeriod.values()) {
            assertThat(calendar.window(period, midnight.minusNanos(1)).end()).isEqualTo(midnight);
            assertThat(calendar.window(period, midnight).start()).isEqualTo(midnight);
        }
        assertThat(calendar.window(LimitPeriod.DAILY, midnight).end())
                .isEqualTo(first.plusDays(1).atStartOfDay(zone).toInstant());
        assertThat(calendar.window(LimitPeriod.MONTHLY, midnight).end())
                .isEqualTo(first.plusMonths(1).atStartOfDay(zone).toInstant());
    }

    @Test
    void missingBearerIsRejectedBeforeReadingPayload() throws Exception {
        var result = mvc.perform(post("/api/authorizations").contentType("application/json")
                .content("{}")).andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(result.getHandler()).isNull();
    }
}
