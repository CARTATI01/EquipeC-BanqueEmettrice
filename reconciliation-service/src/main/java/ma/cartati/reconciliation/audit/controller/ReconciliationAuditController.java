package ma.cartati.reconciliation.audit.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import java.time.Instant;
import java.util.UUID;
import ma.cartati.reconciliation.audit.dto.ReconciliationAuditEventResponse;
import ma.cartati.reconciliation.audit.dto.ReconciliationAuditPage;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent.Actor;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent.Resource;
import ma.cartati.reconciliation.audit.enums.AuditAction;
import ma.cartati.reconciliation.audit.enums.AuditOutcome;
import ma.cartati.reconciliation.audit.repository.ReconciliationAuditRepository.Filter;
import ma.cartati.reconciliation.audit.service.ReconciliationAuditReadService;
import ma.cartati.reconciliation.compensation.controller.CompensationImportErrors.Error;
import ma.cartati.reconciliation.security.CompensationSecurityConfiguration;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(path = "/api/reconciliation/audit/events", produces = MediaType.APPLICATION_JSON_VALUE)
@ApiResponses({
    @ApiResponse(responseCode = "400", description = "Paramètres invalides", content = @Content(schema = @Schema(implementation = Error.class))),
    @ApiResponse(responseCode = "401", description = "Authentification invalide", content = @Content(schema = @Schema(implementation = Error.class))),
    @ApiResponse(responseCode = "403", description = "Rôle interdit ou compte inactif", content = @Content(schema = @Schema(implementation = Error.class))),
    @ApiResponse(responseCode = "503", description = "Dépendance indisponible", content = @Content(schema = @Schema(implementation = Error.class)))
})
public class ReconciliationAuditController {
    private static final String TAG = "Reconciliation Audit";
    private final ReconciliationAuditReadService audit;

    public ReconciliationAuditController(ReconciliationAuditReadService audit) {
        this.audit = audit;
    }

    @GetMapping
    @Operation(operationId = "listReconciliationAuditEvents", tags = TAG,
            description = "ADMIN actif. Tri occurredAt DESC puis id DESC. Borne from inclusive, to exclusive. Cache-Control: no-store.",
            security = @SecurityRequirement(name = "adminBearer"))
    @ApiResponse(responseCode = "200", description = "Page du journal",
            headers = @Header(name = "Cache-Control", schema = @Schema(allowableValues = "no-store")))
    public ReconciliationAuditPage list(
            @Parameter(hidden = true) @RequestAttribute(CompensationSecurityConfiguration.AUDIT_BEARER) String bearer,
            @RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to,
            @RequestParam(required = false) UUID actorId, @RequestParam(required = false) Actor actorType,
            @RequestParam(required = false) AuditAction action, @RequestParam(required = false) Resource resourceType,
            @RequestParam(required = false) UUID resourceId, @RequestParam(required = false) AuditOutcome outcome,
            @Parameter(schema = @Schema(minimum = "0", defaultValue = "0")) @RequestParam(defaultValue = "0") long offset,
            @Parameter(schema = @Schema(minimum = "1", maximum = "100", defaultValue = "25"))
            @RequestParam(defaultValue = "25") int limit) {
        var filter = new Filter(from, to, actorType, actorId, action, resourceType, resourceId, outcome);
        var page = audit.list(bearer, filter, offset, limit);
        return new ReconciliationAuditPage(page.items().stream().map(ReconciliationAuditEventResponse::from).toList(),
                offset, limit, page.hasMore());
    }

    @GetMapping("/{id}")
    @Operation(operationId = "getReconciliationAuditEvent", tags = TAG,
            description = "ADMIN actif. Le motif contrôlé peut être absent. Cache-Control: no-store.",
            security = @SecurityRequirement(name = "adminBearer"))
    @ApiResponse(responseCode = "200", description = "Événement d’audit",
            headers = @Header(name = "Cache-Control", schema = @Schema(allowableValues = "no-store")))
    @ApiResponse(responseCode = "404", description = "Événement introuvable",
            content = @Content(schema = @Schema(implementation = Error.class)))
    public ReconciliationAuditEventResponse detail(
            @Parameter(hidden = true) @RequestAttribute(CompensationSecurityConfiguration.AUDIT_BEARER) String bearer,
            @PathVariable UUID id) {
        return ReconciliationAuditEventResponse.from(audit.detail(bearer, id));
    }
}
