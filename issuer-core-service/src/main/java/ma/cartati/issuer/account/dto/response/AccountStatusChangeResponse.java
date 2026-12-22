package ma.cartati.issuer.account.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;
import ma.cartati.issuer.funding.enums.FundingSourceStatus;

@Schema(name = "AccountStatusChange")
public record AccountStatusChangeResponse(UUID accountId,
        @Schema(allowableValues = {"ACTIVE", "BLOCKED"}) FundingSourceStatus status) {
}
