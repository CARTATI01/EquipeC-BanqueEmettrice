package ma.cartati.issuer.ledger.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import ma.cartati.issuer.ledger.dto.response.ReconciliationLedgerEntry;
import ma.cartati.issuer.ledger.service.InternalLedgerReadService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class InternalLedgerController {
    private final InternalLedgerReadService ledger;

    public InternalLedgerController(InternalLedgerReadService ledger) {
        this.ledger = ledger;
    }

    @GetMapping(path = "/api/internal/ledger", produces = "application/json")
    @Operation(operationId = "get_api_internal_ledger", tags = "Intégration interne",
            description = "CAPTURE et REFUND sur une journée UTC, montants en centimes, tri date puis UUID croissants.",
            security = @SecurityRequirement(name = "reconciliationServiceAuth"))
    @ApiResponse(responseCode = "200", description = "Écritures définitives, éventuellement aucune")
    @ApiResponse(responseCode = "400", description = "Paramètres invalides")
    @ApiResponse(responseCode = "401", description = "JWT technique absent ou invalide")
    @ApiResponse(responseCode = "403", description = "Identité technique interdite")
    @ApiResponse(responseCode = "503", description = "Configuration ou dépendance indisponible")
    public ResponseEntity<List<ReconciliationLedgerEntry>> read(@RequestParam String businessDate,
            @RequestHeader("X-Correlation-ID") String correlationId,
            @RequestHeader(value = "traceparent", required = false) String traceparent) {
        if (!businessDate.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") || correlationId.isBlank()
                || correlationId.indexOf(',') >= 0 || correlationId.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid ledger request");
        }
        LocalDate day;
        try {
            day = LocalDate.parse(businessDate);
        } catch (java.time.format.DateTimeParseException failure) {
            throw new IllegalArgumentException("Invalid business date");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("X-Correlation-ID", correlationId)
                .body(ledger.read(day.atStartOfDay(ZoneOffset.UTC).toInstant(),
                        day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant()));
    }
}
