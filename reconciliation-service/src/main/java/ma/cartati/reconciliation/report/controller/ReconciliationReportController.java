package ma.cartati.reconciliation.report.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import java.util.UUID;
import ma.cartati.reconciliation.report.dto.ReportResponse;
import ma.cartati.reconciliation.report.service.ReportService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ReconciliationReportController {
    private final ReportService reports;

    public ReconciliationReportController(ReportService reports) {
        this.reports = reports;
    }

    @GetMapping(path = "/api/reconciliation/batches/{id}/report", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "get_api_reconciliation_batches__id__report", tags = "Réconciliation",
            summary = "Consulter le rapport financier du batch (ADMIN)",
            description = "Les nets correspondent aux captures moins les remboursements. Un net peut être négatif.",
            security = @SecurityRequirement(name = "adminBearer"))
    @ApiResponse(responseCode = "200", description = "Rapport en centimes")
    @ApiResponse(responseCode = "400", description = "Identifiant invalide")
    @ApiResponse(responseCode = "401", description = "Authentification requise")
    @ApiResponse(responseCode = "403", description = "Administrateur actif requis")
    @ApiResponse(responseCode = "404", description = "Rapport absent")
    @ApiResponse(responseCode = "409", description = "Rapport incompatible avec le format demandé")
    @ApiResponse(responseCode = "503", description = "Service indisponible")
    public ReportResponse get(@PathVariable UUID id) {
        return reports.get(id);
    }
}
