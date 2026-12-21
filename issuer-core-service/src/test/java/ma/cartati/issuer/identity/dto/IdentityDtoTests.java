package ma.cartati.issuer.identity.dto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validation;
import java.util.UUID;
import ma.cartati.issuer.identity.dto.request.IdentityRequest;
import ma.cartati.issuer.identity.enums.IdentityStatus;
import ma.cartati.issuer.identity.mapper.IdentityMapper;
import ma.cartati.issuer.identity.service.IdentityVerificationService.Result;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.json.JsonTest;

@JsonTest
class IdentityDtoTests {

    @Autowired
    private ObjectMapper json;

    @ParameterizedTest
    @EnumSource(IdentityRequest.Decision.class)
    void acceptsAndMapsBothAllowedDecisions(IdentityRequest.Decision decision) throws Exception {
        IdentityRequest request = json.readValue("{\"status\":\"%s\"}".formatted(decision), IdentityRequest.class);

        try (var validation = Validation.buildDefaultValidatorFactory()) {
            assertThat(validation.getValidator().validate(request)).isEmpty();
        }
        assertThat(IdentityMapper.toStatus(request).name()).isEqualTo(decision.name());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"UNVERIFIED\"", "\"UNKNOWN\"", "\"verified\"", "0", "true", "{}", "[\"VERIFIED\"]"})
    void rejectsUnsupportedStatusesAndNonStringValues(String value) {
        assertThatThrownBy(() -> json.readValue("{\"status\":" + value + "}", IdentityRequest.class))
                .isInstanceOf(JsonMappingException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"status\":null}"})
    void beanValidationRejectsMissingOrNullStatus(String body) throws Exception {
        IdentityRequest request = json.readValue(body, IdentityRequest.class);

        try (var validation = Validation.buildDefaultValidatorFactory()) {
            assertThat(validation.getValidator().validate(request))
                    .extracting(error -> error.getPropertyPath().toString())
                    .containsExactly("status");
        }
    }

    @Test
    void cannotBindAgentOrDecisionDateToTheRequest() throws Exception {
        var request = json.readValue("""
                {"status":"VERIFIED","verifiedBy":"00000000-0000-0000-0000-000000000001",
                 "agentId":"00000000-0000-0000-0000-000000000002","decidedAt":"2026-12-20T12:00:00Z"}
                """, IdentityRequest.class);

        assertThat(IdentityMapper.toStatus(request)).isEqualTo(IdentityStatus.VERIFIED);
        assertThat(json.readTree(json.writeValueAsString(request)))
                .isEqualTo(json.readTree("{\"status\":\"VERIFIED\"}"));
    }

    @ParameterizedTest
    @EnumSource(IdentityStatus.class)
    void serializesExactlyTheContractFieldsForEveryResponseStatus(IdentityStatus status) throws Exception {
        UUID clientId = UUID.fromString("b0000000-0000-0000-0000-000000000001");
        var response = IdentityMapper.toResponse(new Result(clientId, status));

        assertThat(json.readTree(json.writeValueAsString(response))).isEqualTo(json.readTree(
                "{\"clientId\":\"%s\",\"status\":\"%s\"}".formatted(clientId, status)));
    }
}
