package ma.cartati.reconciliation.reconciliation.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Collections;
import java.util.UUID;
import ma.cartati.reconciliation.reconciliation.dto.BatchRequest;
import ma.cartati.reconciliation.reconciliation.dto.BatchResponse;
import ma.cartati.reconciliation.reconciliation.service.ReconciliationBatchService;
import ma.cartati.reconciliation.security.CompensationSecurityConfiguration;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(path = "/api/reconciliation/batches", produces = MediaType.APPLICATION_JSON_VALUE)
@SecurityScheme(name = "adminBearer", type = SecuritySchemeType.HTTP, scheme = "bearer")
public class ReconciliationBatchController {
    private static final String KEY = "Idempotency-Key";
    private final ReconciliationBatchService batches;

    public ReconciliationBatchController(ReconciliationBatchService batches) {
        this.batches = batches;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "post_api_reconciliation_batches", tags = "Réconciliation",
            summary = "Lancer un batch sur un fichier validé (ADMIN)",
            security = @SecurityRequirement(name = "adminBearer"),
            parameters = @Parameter(name = KEY, in = ParameterIn.HEADER, required = true,
                    schema = @Schema(type = "string", minLength = 16, maxLength = 128)))
    @ApiResponse(responseCode = "202", description = "Batch accepté")
    @ApiResponse(responseCode = "400", description = "Requête invalide")
    @ApiResponse(responseCode = "401", description = "Authentification requise")
    @ApiResponse(responseCode = "403", description = "Rôle interdit")
    @ApiResponse(responseCode = "404", description = "Fichier absent")
    @ApiResponse(responseCode = "409", description = "Fichier non validé, batch actif ou conflit d'idempotence")
    @ApiResponse(responseCode = "503", description = "User Service ou moteur indisponible")
    public ResponseEntity<BatchResponse> launch(@Valid @RequestBody BatchRequest request,
            @RequestAttribute(CompensationSecurityConfiguration.BATCH_ACTOR) UUID actor, HttpServletRequest http) {
        var values = Collections.list(http.getHeaders(KEY));
        if (values.size() != 1 || !values.getFirst().matches("[^,\\p{Cntrl}]{16,128}") || values.getFirst().isBlank()) {
            throw new IllegalArgumentException("Invalid idempotency key");
        }
        return ResponseEntity.accepted().body(batches.launch(actor, values.getFirst(), request.fileId()));
    }

    @GetMapping("/{id}")
    @Operation(operationId = "get_api_reconciliation_batches__id_", tags = "Réconciliation",
            summary = "Consulter un batch (ADMIN)", security = @SecurityRequirement(name = "adminBearer"))
    @ApiResponse(responseCode = "200", description = "État du batch")
    @ApiResponse(responseCode = "400", description = "Identifiant invalide")
    @ApiResponse(responseCode = "401", description = "Authentification requise")
    @ApiResponse(responseCode = "403", description = "Rôle interdit")
    @ApiResponse(responseCode = "404", description = "Batch absent")
    @ApiResponse(responseCode = "503", description = "Dépendance indisponible")
    public BatchResponse status(@PathVariable UUID id) {
        return batches.status(id);
    }
}
