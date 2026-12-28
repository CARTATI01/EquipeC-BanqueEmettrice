package ma.cartati.issuer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {"eureka.client.enabled=false", "spring.cloud.discovery.enabled=false",
        "issuer.card.bin=01234567", "issuer.card.reveal.enabled=true"})
@AutoConfigureMockMvc
@ActiveProfiles({"local", "swagger"})
class CardRevealOpenApiTests extends IsolatedH2IntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    @Test
    void documentsEnabledRoutesAndControlsWithoutSensitiveExamples() throws Exception {
        var result = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        var api = mapper.readTree(result.getResponse().getContentAsByteArray());
        var path = "/api/cards/{id}/sensitive-details/requests";
        var create = api.path("paths").path(path).path("post");
        var consume = api.path("paths").path(path + "/{requestId}/consume").path("post");
        assertThat(create.path("operationId").asText()).isEqualTo("createCardRevealRequest");
        assertThat(consume.path("operationId").asText()).isEqualTo("consumeCardRevealRequest");
        assertThat(consume.at("/security/0").has("bearerAuth")).isTrue();
        assertThat(consume.at("/responses/429/description").asText()).isEqualTo("CARD_REVEAL_RATE_LIMITED");
        assertThat(consume.at("/responses/200/headers/Cache-Control/schema/example").asText()).isEqualTo("no-store");
        assertThat(api.at("/components/schemas/CardRevealPassword/properties/password/writeOnly").asBoolean()).isTrue();
        assertThat(api.at("/components/schemas/CardSensitiveDetails/properties/pan/pattern").asText()).isEqualTo("^[0-9]{16}$");
        assertThat(api.at("/components/schemas/CardSensitiveDetails/properties/cvv").has("example")).isFalse();
    }
}
