package ma.cartati.issuer.identity.dto.request;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotNull;

@JsonIgnoreProperties(ignoreUnknown = true)
public record IdentityRequest(@NotNull Decision status) {

    public enum Decision {
        VERIFIED,
        REJECTED;

        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static Decision fromJson(JsonNode value) {
            if (!value.isTextual()) {
                throw new IllegalArgumentException("status must be a string");
            }
            return Decision.valueOf(value.textValue());
        }
    }
}
