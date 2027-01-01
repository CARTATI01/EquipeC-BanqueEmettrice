package ma.cartati.reconciliation.discrepancy.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Collections;
import ma.cartati.reconciliation.discrepancy.dto.ResolutionRequest;
import ma.cartati.reconciliation.security.CompensationSecurityConfiguration;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import java.util.List;
import java.util.UUID;
import ma.cartati.reconciliation.discrepancy.dto.DiscrepancyResponse;
import ma.cartati.reconciliation.discrepancy.service.DiscrepancyService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(path = "/api/reconciliation", produces = MediaType.APPLICATION_JSON_VALUE)
@SecurityRequirement(name = "adminBearer")
@ApiResponse(responseCode = "400", description = "Requête invalide")
@ApiResponse(responseCode = "401", description = "Authentification requise")
@ApiResponse(responseCode = "403", description = "Administrateur actif requis")
@ApiResponse(responseCode = "404", description = "Ressource absente")
@ApiResponse(responseCode = "409", description = "Conflit métier ou clé réutilisée")
@ApiResponse(responseCode = "503", description = "Service indisponible")
public class DiscrepancyController {
    private final DiscrepancyService service;

    public DiscrepancyController(DiscrepancyService service) {
        this.service = service;
    }

    @GetMapping("/batches/{id}/discrepancies")
    @Operation(operationId = "get_api_reconciliation_batches__id__discrepancies",
            tags = "Réconciliation", summary = "Consulter les écarts du batch (ADMIN)")
    @ApiResponse(responseCode = "200", description = "Écarts avec montants en centimes")
    public List<DiscrepancyResponse> list(@PathVariable UUID id) {
        return service.list(id);
    }

    @PostMapping(path = "/discrepancies/{id}/resolution", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "post_api_reconciliation_discrepancies__id__resolution",
            tags = "Réconciliation", summary = "Documenter une résolution après vérification (ADMIN)",
            description = "Clôture motivée et définitive sans modification du journal ni du solde.",
            parameters = @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true,
                    schema = @Schema(type = "string", minLength = 16, maxLength = 128)))
    @ApiResponse(responseCode = "200", description = "Écart résolu ou réponse initiale sur rejeu")
    public DiscrepancyResponse resolve(@PathVariable UUID id, @Valid @RequestBody ResolutionRequest request,
            @RequestAttribute(CompensationSecurityConfiguration.BATCH_ACTOR) UUID admin, HttpServletRequest http) {
        var keys = Collections.list(http.getHeaders("Idempotency-Key"));
        if (keys.size() != 1) throw new IllegalArgumentException("Single key required");
        return service.resolve(id, admin, keys.getFirst(), request.comment());
    }
}
