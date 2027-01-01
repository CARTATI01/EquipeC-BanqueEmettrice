package ma.cartati.reconciliation.compensation.controller;

import java.time.Instant;
import jakarta.servlet.http.HttpServletRequest;
import ma.cartati.reconciliation.audit.controller.ReconciliationAuditController;
import ma.cartati.reconciliation.audit.service.ReconciliationAuditReadService;
import ma.cartati.reconciliation.compensation.service.CompensationImportService;
import ma.cartati.reconciliation.security.CompensationSecurityConfiguration;
import ma.cartati.reconciliation.reconciliation.controller.ReconciliationBatchController;
import ma.cartati.reconciliation.reconciliation.service.BatchRejected;
import ma.cartati.reconciliation.discrepancy.controller.DiscrepancyController;
import ma.cartati.reconciliation.discrepancy.service.DiscrepancyService;
import ma.cartati.reconciliation.report.controller.ReconciliationReportController;
import ma.cartati.reconciliation.report.service.ReportService;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = {CompensationImportController.class, ReconciliationBatchController.class,
        ReconciliationAuditController.class, DiscrepancyController.class, ReconciliationReportController.class})
public class CompensationImportErrors {
    @ExceptionHandler(ReportService.Missing.class)
    ResponseEntity<Error> reportMissing() {
        return error(HttpStatus.NOT_FOUND, "REPORT_NOT_FOUND", "Rapport introuvable");
    }

    @ExceptionHandler(ReportService.Conflict.class)
    ResponseEntity<Error> reportConflict() {
        return error(HttpStatus.CONFLICT, "REPORT_CONFLICT", "Plusieurs devises ou montant hors limites");
    }

    @ExceptionHandler(DiscrepancyService.Missing.class)
    ResponseEntity<Error> discrepancyMissing() {
        return error(HttpStatus.NOT_FOUND, "DISCREPANCY_NOT_FOUND", "Écart introuvable");
    }

    @ExceptionHandler(DiscrepancyService.Conflict.class)
    ResponseEntity<Error> resolutionConflict() {
        return error(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", "Résolution incompatible");
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            ma.cartati.reconciliation.compensation.service.InvalidCompensationIntegrity.class,
            IllegalArgumentException.class, org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    ResponseEntity<Error> invalid() {
        return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Requête de compensation invalide");
    }

    @ExceptionHandler(CompensationImportService.Conflict.class)
    ResponseEntity<Error> conflict() {
        return error(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", "Conflit de compensation");
    }

    @ExceptionHandler(BatchRejected.class)
    ResponseEntity<Error> batchRejected(BatchRejected failure) {
        var status = switch (failure.code()) {
            case COMPENSATION_FILE_NOT_FOUND, BATCH_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case RECONCILIATION_ENGINE_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> HttpStatus.CONFLICT;
        };
        return error(status, failure.code().name(), status.getReasonPhrase());
    }

    @ExceptionHandler(CompensationSecurityConfiguration.Unauthenticated.class)
    ResponseEntity<Error> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).header("WWW-Authenticate", "Bearer")
                .body(new Error("AUTHENTICATION_REQUIRED", "Authentification requise", Instant.now()));
    }

    @ExceptionHandler(CompensationSecurityConfiguration.Forbidden.class)
    ResponseEntity<Error> forbidden() {
        return error(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Accès refusé");
    }

    @ExceptionHandler({CompensationSecurityConfiguration.Unavailable.class, DataAccessException.class,
            TransactionException.class, jakarta.persistence.PersistenceException.class})
    ResponseEntity<Error> unavailable(HttpServletRequest request) {
        if (request.getAttribute(CompensationSecurityConfiguration.AUDIT_BEARER) != null) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "AUDIT_UNAVAILABLE", "Journal indisponible");
        }
        return error(HttpStatus.SERVICE_UNAVAILABLE, "COMPENSATION_UNAVAILABLE", "Import indisponible");
    }

    @ExceptionHandler(ReconciliationAuditReadService.NotFound.class)
    ResponseEntity<Error> auditNotFound() {
        return error(HttpStatus.NOT_FOUND, "AUDIT_EVENT_NOT_FOUND", "Événement introuvable");
    }

    private static ResponseEntity<Error> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(new Error(code, message, Instant.now()));
    }

    public record Error(String code, String message, Instant timestamp) {}
}
