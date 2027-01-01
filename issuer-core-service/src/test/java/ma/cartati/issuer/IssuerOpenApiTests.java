package ma.cartati.issuer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "eureka.client.enabled=false", "spring.cloud.discovery.enabled=false", "issuer.card.bin=01234567"
})
@AutoConfigureMockMvc
@ActiveProfiles({"local", "swagger"})
class IssuerOpenApiTests extends IsolatedH2IntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper mapper;

    @Test
    void servesTheUiAndItsConfigurationWithSwagger() throws Exception {
        mvc.perform(get("/swagger-ui.html")).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/swagger-ui/index.html"));
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
        mvc.perform(get("/swagger-ui/swagger-ui-bundle.js")).andExpect(status().isOk());
        mvc.perform(get("/v3/api-docs/swagger-config")).andExpect(status().isOk())
                .andExpect(jsonPath("$.url").value("/v3/api-docs"));
        mvc.perform(get("/v3/api-docs.yaml")).andExpect(status().isOk());
        mvc.perform(post("/v3/api-docs")).andExpect(status().isUnauthorized());
    }

    @Test
    void documentsTheAvailableOperationsAndTheirSchemas() throws Exception {
        var result = mvc.perform(get("/v3/api-docs")).andReturn();
        assertThat(result.getResolvedException()).isNull();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode api = mapper.readTree(result.getResponse().getContentAsByteArray());
        assertThat(api.path("openapi").asText()).startsWith("3.0.");
        var paths = api.path("paths");
        assertThat(api.at("/components/securitySchemes/IssuerbearerAuth/scheme").asText()).isEqualTo("bearer");
        assertThat(api.at("/components/schemas/Otp/properties/otp/example").asText()).isEqualTo("******");
        paths.fields().forEachRemaining(entry -> {
            if (entry.getKey().startsWith("/api/authorizations") || entry.getKey().startsWith("/api/transactions/")) {
                var op = entry.getValue().path("post");
                assertThat(op.at("/security/0/IssuerbearerAuth").isArray()).isTrue();
                assertThat(op.at("/responses/200/content/application~1json/schema/$ref").asText())
                        .isEqualTo("#/components/schemas/Decision");
            }
        });
        assertThat(paths.fieldNames()).toIterable().containsExactlyInAnyOrder("/api/accounts",
                "/api/authorizations", "/api/authorizations/{transactionId}/otp",
                "/api/transactions/{transactionId}/capture", "/api/transactions/{transactionId}/reversal",
                "/api/transactions/{transactionId}/refunds",
                "/api/accounts/me", "/api/accounts/{id}", "/api/accounts/{id}/balance", "/api/clients/{id}/identity",
                "/api/accounts/{id}/block", "/api/accounts/{id}/unblock", "/api/accounts/{id}/deposits",
                "/api/accounts/{id}/operations", "/api/audit/events", "/api/audit/events/{id}",
                "/api/cards", "/api/cards/me", "/api/cards/{id}", "/api/cards/{id}/prepaid-balance",
                "/api/cards/{id}/block", "/api/cards/{id}/closure", "/api/cards/{id}/recharges");
        assertThat(paths.path("/api/accounts").fieldNames()).toIterable().containsExactlyInAnyOrder("get", "post");
        for (String path : List.of("/api/accounts/me", "/api/accounts/{id}", "/api/accounts/{id}/balance")) {
            assertThat(paths.path(path).fieldNames()).toIterable().containsExactly("get");
        }
        var identityPath = paths.path("/api/clients/{id}/identity");
        assertThat(identityPath.fieldNames()).toIterable().containsExactlyInAnyOrder(expectedIdentityMethods());
        var identity = identityPath.path("get");
        assertThat(identity.at("/operationId").asText()).isEqualTo("get_api_clients__id__identity");
        assertThat(identity.at("/tags/0").asText()).isEqualTo("Identity Verification");
        assertThat(identity.at("/responses/200/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/IdentityResponse");
        assertThat(identity.path("responses").has("409")).isFalse();
        assertThat(api.at("/components/schemas/IdentityResponse/properties").fieldNames()).toIterable()
                .containsExactlyInAnyOrder("clientId", "status");
        for (String path : List.of("/api/accounts", "/api/accounts/me")) {
            assertThat(paths.path(path).at("/get/responses/200/content/application~1json/schema/items/$ref").asText())
                    .isEqualTo("#/components/schemas/AccountResponse");
        }
        var open = paths.path("/api/accounts").path("post");
        assertThat(open.at("/tags/0").asText()).isEqualTo("Bank Accounts");
        assertThat(open.at("/parameters/0/name").asText()).isEqualTo("Idempotency-Key");
        assertThat(open.at("/parameters/0/required").asBoolean()).isTrue();
        assertThat(open.at("/parameters/0/schema/minLength").asInt()).isEqualTo(16);
        assertThat(open.at("/parameters/0/schema/maxLength").asInt()).isEqualTo(128);
        assertThat(open.at("/responses/201/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/AccountResponse");
        assertThat(open.at("/responses/409/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/ApiError");
        assertThat(api.at("/components/securitySchemes/bearerAuth/scheme").asText()).isEqualTo("bearer");
        assertThat(api.at("/components/securitySchemes/bearerAuth/bearerFormat").asText()).isEqualTo("JWT");
        assertThat(api.at("/security/0").has("bearerAuth")).isTrue();
        assertThat(api.at("/components/schemas/OpenAccountRequest/properties/clientId/format").asText()).isEqualTo("uuid");
        assertThat(api.at("/components/schemas/OpenAccountRequest/properties/currency/example").asText()).isEqualTo("MAD");
        for (String schema : List.of("AccountResponse", "BalanceResponse")) {
            for (String property : List.of("balance", "reservedAmount", "availableBalance")) {
                var amount = api.at("/components/schemas/" + schema + "/properties/" + property);
                assertThat(amount.path("type").asText()).isEqualTo("integer");
                assertThat(amount.path("format").asText()).isEqualTo("int64");
            }
        }
        assertStatusOperation(api, "block", "BlockAccountRequest", "BLOCKED", "ACCOUNT_ALREADY_BLOCKED",
                "OPERATIONAL_REVIEW", "SUSPECTED_ACCOUNT_MISUSE");
        assertStatusOperation(api, "unblock", "UnblockAccountRequest", "ACTIVE", "ACCOUNT_ALREADY_ACTIVE",
                "REVIEW_COMPLETED", "ERRONEOUS_BLOCK_CORRECTED");
        var statusChange = api.at("/components/schemas/AccountStatusChange");
        var deposit = paths.path("/api/accounts/{id}/deposits").path("post");
        var operations = paths.path("/api/accounts/{id}/operations").path("get");
        assertThat(operations.path("operationId").asText()).isEqualTo("get_api_accounts__id__operations");
        assertThat(operations.at("/parameters/1/schema/default").asInt(-1)).isZero();
        assertThat(operations.at("/parameters/2/schema/default").asInt()).isEqualTo(20);
        assertThat(operations.at("/parameters/2/schema/maximum").asInt()).isEqualTo(100);
        assertThat(operations.at("/responses/200/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/OperationPage");
        assertThat(deposit.path("operationId").asText()).isEqualTo("post_api_accounts__id__deposits");
        assertThat(deposit.at("/parameters/1/name").asText()).isEqualTo("Idempotency-Key");
        assertThat(deposit.at("/responses/201/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/DepositResponse");
        assertThat(api.at("/components/schemas/DepositRequest/properties/amount/format").asText()).isEqualTo("int64");
        assertThat(statusChange.path("properties").fieldNames()).toIterable().containsExactlyInAnyOrder("accountId", "status");
        assertThat(statusChange.path("required")).extracting(JsonNode::asText).containsExactlyInAnyOrder("accountId", "status");
        assertThat(statusChange.at("/properties/accountId/format").asText()).isEqualTo("uuid");
        assertThat(statusChange.at("/properties/status/enum")).extracting(JsonNode::asText).containsExactly("ACTIVE", "BLOCKED");
    }

    String[] expectedIdentityMethods() {
        return new String[]{"get"};
    }

    private static void assertStatusOperation(JsonNode api, String action, String request, String status, String conflict,
                                              String... reasons) {
        var path = api.path("paths").path("/api/accounts/{id}/" + action);
        assertThat(path.fieldNames()).toIterable().containsExactly("patch");
        var patch = path.path("patch");
        assertThat(patch.at("/operationId").asText()).isEqualTo("patch_api_accounts__id__" + action);
        assertThat(patch.at("/tags/0").asText()).isEqualTo("Bank Accounts");
        assertThat(patch.at("/security/0").has("bearerAuth")).isTrue();
        assertThat(patch.path("description").asText()).contains("AGENT", "résultat initial");
        assertThat(patch.at("/parameters/0/schema/format").asText()).isEqualTo("uuid");
        assertThat(patch.at("/parameters/1/name").asText()).isEqualTo("Idempotency-Key");
        assertThat(patch.at("/parameters/1/required").asBoolean()).isTrue();
        assertThat(patch.at("/parameters/1/schema/minLength").asInt()).isEqualTo(16);
        assertThat(patch.at("/parameters/1/schema/maxLength").asInt()).isEqualTo(128);
        assertThat(patch.at("/requestBody/required").asBoolean()).isTrue();
        assertThat(patch.at("/requestBody/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/" + request);
        var schema = api.path("components").path("schemas").path(request);
        assertThat(schema.path("required")).extracting(JsonNode::asText).containsExactly("reason");
        assertThat(schema.at("/properties/reason/enum")).extracting(JsonNode::asText).containsExactly(reasons);
        var responses = patch.path("responses");
        assertThat(responses.fieldNames()).toIterable().containsExactlyInAnyOrder("200", "400", "401", "403",
                "404", "406", "409", "415", "500", "503");
        assertThat(responses.at("/200/content/application~1json/example/status").asText()).isEqualTo(status);
        assertThat(responses.at("/409/description").asText()).contains(conflict, "ACCOUNT_CLOSED", "IDEMPOTENCY_CONFLICT");
    }

    @Test
    void documentationDoesNotGrantBusinessAccess() throws Exception {
        mvc.perform(get("/api/accounts/me").header("X-User-Role", "CLIENT"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
        mvc.perform(get("/api/clients/00000000-0000-4000-8000-000000000001/identity"))
                .andExpect(status().isUnauthorized());
    }
}
