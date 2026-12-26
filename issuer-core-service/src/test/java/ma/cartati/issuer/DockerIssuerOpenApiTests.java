package ma.cartati.issuer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

// Reuse the HTTP assertions with Docker settings and the same isolated H2 fixture.
@ActiveProfiles(profiles = {"docker", "swagger"}, inheritProfiles = false)
@TestPropertySource(properties = {"issuer.core.base-url=http://localhost:8082", "issuer.identity.put-enabled=true"})
class DockerIssuerOpenApiTests extends IssuerOpenApiTests {

    @Override
    String[] expectedIdentityMethods() {
        return new String[]{"get", "put"};
    }

    @Test
    void documentsIdentityPutWithItsSecurityAndContract() throws Exception {
        var result = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        var api = mapper.readTree(result.getResponse().getContentAsByteArray());
        var put = api.path("paths").path("/api/clients/{id}/identity").path("put");
        assertThat(put.path("operationId").asText()).isEqualTo("put_api_clients__id__identity");
        assertThat(put.at("/tags/0").asText()).isEqualTo("Identity Verification");
        assertThat(put.at("/security/0").has("bearerAuth")).isTrue();
        assertThat(put.at("/parameters/0/schema/format").asText()).isEqualTo("uuid");
        assertThat(put.at("/parameters/1/name").asText()).isEqualTo("Idempotency-Key");
        assertThat(put.at("/parameters/1/required").asBoolean()).isTrue();
        assertThat(put.at("/parameters/1/schema/minLength").asInt()).isEqualTo(16);
        assertThat(put.at("/parameters/1/schema/maxLength").asInt()).isEqualTo(128);
        assertThat(put.at("/requestBody/required").asBoolean()).isTrue();
        assertThat(put.at("/requestBody/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/IdentityRequest");
        assertThat(api.at("/components/schemas/IdentityRequest/properties/status/enum"))
                .extracting(JsonNode::asText).containsExactlyInAnyOrder("VERIFIED", "REJECTED");
        assertThat(put.path("responses").fieldNames()).toIterable().containsExactlyInAnyOrder(
                "200", "400", "401", "403", "404", "406", "409", "415", "500", "503");
        assertThat(put.at("/responses/200/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/IdentityResponse");
        assertThat(put.at("/responses/409/description").asText()).contains("INVALID_IDENTITY_TRANSITION",
                "IDENTITY_DECISION_CONFLICT", "IDEMPOTENCY_CONFLICT");
    }
}
