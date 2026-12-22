package ma.cartati.issuer.account.dto.request;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotNull;
import ma.cartati.issuer.account.enums.AccountUnblockReason;

public record UnblockAccountRequest(@NotNull AccountUnblockReason reason) {

    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    static UnblockAccountRequest fromJson(@JsonProperty("reason") JsonNode reason) {
        if (reason == null || !reason.isTextual()) {
            throw new IllegalArgumentException("Reason must be a string");
        }
        for (var allowed : AccountUnblockReason.values()) {
            if (allowed.name().equals(reason.textValue())) {
                return new UnblockAccountRequest(allowed);
            }
        }
        throw new IllegalArgumentException("Invalid reason");
    }
}
