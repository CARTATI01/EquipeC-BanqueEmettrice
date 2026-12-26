package ma.cartati.issuer.deposit.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

public record DepositRequest(@NotBlank String operationId, @Positive long amount, @Pattern(regexp = "MAD") String currency) {
    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    static DepositRequest fromJson(@JsonProperty("operationId") JsonNode operationId,
                                   @JsonProperty("amount") JsonNode amount, @JsonProperty("currency") JsonNode currency) {
        if (operationId == null || !operationId.isTextual() || currency == null || !currency.isTextual()
                || amount == null || !amount.isIntegralNumber() || !amount.canConvertToLong()) {
            throw new IllegalArgumentException("Invalid deposit request");
        }
        return new DepositRequest(operationId.textValue(), amount.longValue(), currency.textValue());
    }
}
