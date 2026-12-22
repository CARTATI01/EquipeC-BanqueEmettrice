package ma.cartati.issuer.account.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import ma.cartati.issuer.common.HttpInputs;

public record OpenAccountRequest(
        @NotNull @Pattern(regexp = HttpInputs.UUID_FORMAT) String clientId,
        @NotNull @Pattern(regexp = "MAD") String currency) {
}
