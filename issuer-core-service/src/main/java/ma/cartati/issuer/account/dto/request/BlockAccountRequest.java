package ma.cartati.issuer.account.dto.request;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotNull;
import ma.cartati.issuer.account.enums.AccountBlockReason;

public record BlockAccountRequest(@NotNull AccountBlockReason reason) {

    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    static BlockAccountRequest fromJson(@JsonProperty("reason") JsonNode reason) {
        if (reason == null || !reason.isTextual()) {
            throw new IllegalArgumentException("Reason must be a string");
        }
        for (var allowed : AccountBlockReason.values()) {
            if (allowed.name().equals(reason.textValue())) {
                return new BlockAccountRequest(allowed);
            }
        }
        throw new IllegalArgumentException("Invalid reason");
    }
}
