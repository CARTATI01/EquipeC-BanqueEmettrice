package ma.cartati.issuer.ledger.controller;

import io.swagger.v3.oas.annotations.Hidden;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import ma.cartati.issuer.exception.ApiError;
import ma.cartati.issuer.ledger.repository.ReconciliationLedgerReader;
import ma.cartati.issuer.ledger.service.LedgerBusinessDay;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;

@Hidden
@RestController
public class InternalLedgerController {
    private final ReconciliationLedgerReader ledger;
    private final Optional<LedgerBusinessDay> calendar;

    public InternalLedgerController(ReconciliationLedgerReader ledger, Optional<LedgerBusinessDay> calendar) {
        this.ledger = ledger;
        this.calendar = calendar;
    }

    @GetMapping(path = "/api/internal/ledger", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> read(@RequestParam MultiValueMap<String, String> query,
                                  @RequestHeader HttpHeaders headers) {
        var dates = query.get("businessDate");
        var correlation = headers.get("X-Correlation-ID");
        if (dates == null || dates.size() != 1 || !dates.getFirst().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")
                || correlation == null || correlation.size() != 1 || correlation.getFirst().isBlank()) {
            return badRequest();
        }
        LocalDate day;
        try {
            day = LocalDate.parse(dates.getFirst());
        } catch (DateTimeParseException invalid) {
            return badRequest();
        }
        try {
            var range = calendar.orElseThrow().resolve(day);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(ledger.read(range.startInclusive(), range.endExclusive()));
        } catch (RuntimeException unavailable) {
            return ResponseEntity.status(503).cacheControl(CacheControl.noStore())
                    .body(ApiError.of("SERVICE_UNAVAILABLE", "Journal indisponible"));
        }
    }

    private ResponseEntity<ApiError> badRequest() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(ApiError.of("INVALID_REQUEST", "Requête invalide"));
    }
}
