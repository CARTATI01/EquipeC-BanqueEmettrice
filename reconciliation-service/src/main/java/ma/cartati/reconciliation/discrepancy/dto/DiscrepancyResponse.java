package ma.cartati.reconciliation.discrepancy.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;
import ma.cartati.reconciliation.discrepancy.enums.DiscrepancyStatus;
import ma.cartati.reconciliation.discrepancy.enums.DiscrepancyType;

@Schema(name = "Discrepancy", requiredProperties = {"id", "operationId", "type", "status"})
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DiscrepancyResponse(UUID id, String operationId, DiscrepancyType type,
        Long expectedAmount, Long actualAmount, DiscrepancyStatus status, String transactionId,
        String currency, @Schema(description = "C moins B, en centimes de la même devise") Long difference) {}
