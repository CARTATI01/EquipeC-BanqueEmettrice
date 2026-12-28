package ma.cartati.issuer.card.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Instant;

public record VirtualIssue(@NotBlank @Schema(format = "uuid") String accountId,
                           @Positive long maxAmount, boolean singleUse,
                           @NotNull Instant expiresAt, String allowedMerchantId) {
    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    static VirtualIssue fromJson(@JsonProperty("accountId") JsonNode account,
            @JsonProperty("maxAmount") JsonNode amount, @JsonProperty("singleUse") JsonNode singleUse,
            @JsonProperty("expiresAt") JsonNode expiresAt, @JsonProperty("allowedMerchantId") JsonNode merchant) {
        if (account == null || !account.isTextual() || amount == null || !amount.isIntegralNumber()
                || !amount.canConvertToLong() || singleUse == null || !singleUse.isBoolean()
                || expiresAt == null || !expiresAt.isTextual()
                || (merchant != null && (merchant.isNull() || !merchant.isTextual() || merchant.textValue().isBlank()))) {
            throw new IllegalArgumentException("Invalid virtual issuance request");
        }
        return new VirtualIssue(account.textValue(), amount.longValue(), singleUse.booleanValue(),
                Instant.parse(expiresAt.textValue()), merchant == null ? null : merchant.textValue());
    }
}
