package ma.cartati.issuer.account.dto.response;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ma.cartati.issuer.ledger.enums.LedgerDirection;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;

@Schema(requiredProperties = {"page", "size", "totalElements", "content"})
public record OperationPage(@Schema(minimum = "0") int page, @Schema(minimum = "1", maximum = "100") int size,
                            @Schema(minimum = "0") long totalElements, List<Operation> content) {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(requiredProperties = {"operationId", "type", "direction", "amount", "currency", "createdAt"})
    public record Operation(String operationId, LedgerEntryType type, LedgerDirection direction,
                            @Schema(minimum = "0") long amount, String currency,
                            @JsonFormat(shape = JsonFormat.Shape.STRING) Instant createdAt,
                            String transactionId, UUID accountId, UUID fundingSourceId) {
    }
}
