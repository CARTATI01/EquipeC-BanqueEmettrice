package ma.cartati.issuer.account.dto.response;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.funding.enums.FundingSourceStatus;

public record AccountResponse(UUID id, UUID clientId, String accountNumber, String currency, long balance,
                              long reservedAmount, long availableBalance, FundingSourceStatus status,
                              @JsonFormat(shape = JsonFormat.Shape.STRING) Instant createdAt) {
}
