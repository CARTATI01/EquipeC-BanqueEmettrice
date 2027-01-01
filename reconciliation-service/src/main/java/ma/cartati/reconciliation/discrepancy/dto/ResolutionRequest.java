package ma.cartati.reconciliation.discrepancy.dto;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import ma.cartati.reconciliation.compensation.dto.CompensationImportRequest;

@Schema(name = "Resolution")
public record ResolutionRequest(
        @NotBlank @JsonDeserialize(using = CompensationImportRequest.StrictString.class)
        @Schema(example = "Montant confirmé après contrôle du justificatif") String comment) {
    @Override public String toString() { return "ResolutionRequest[redacted]"; }
}
