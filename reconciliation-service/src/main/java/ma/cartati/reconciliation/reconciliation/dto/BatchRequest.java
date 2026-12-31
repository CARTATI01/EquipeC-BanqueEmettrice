package ma.cartati.reconciliation.reconciliation.dto;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotBlank;
import ma.cartati.reconciliation.compensation.dto.CompensationImportRequest.StrictString;

public record BatchRequest(@NotBlank @JsonDeserialize(using = StrictString.class) String fileId) {}
