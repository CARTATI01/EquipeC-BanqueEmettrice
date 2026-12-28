package ma.cartati.issuer.card.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record PrepaidIssue(
        @NotBlank @Schema(format = "uuid") String clientId,
        @NotNull @Pattern(regexp = "ANONYMOUS|VERIFIED")
        @Schema(allowableValues = {"ANONYMOUS", "VERIFIED"},
                description = "Niveau déclaré, vérifié à partir de l’identité côté serveur") String identificationLevel) {}
