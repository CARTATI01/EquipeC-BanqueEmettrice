package ma.cartati.issuer.payment.controller;

import static ma.cartati.issuer.payment.controller.PaymentAuthorizationController.requestKey;
import static ma.cartati.issuer.payment.controller.PaymentAuthorizationController.switchCaller;
import static ma.cartati.issuer.payment.controller.PaymentAuthorizationController.traceId;

import ma.cartati.issuer.exception.ApiError;
import ma.cartati.issuer.ledger.service.LedgerEntryService;
import ma.cartati.issuer.payment.dto.request.CaptureRequest;
import ma.cartati.issuer.payment.dto.response.DecisionResponse;
import ma.cartati.issuer.payment.service.PaymentAuthorizationService;
import ma.cartati.issuer.payment.service.PaymentCaptureService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PaymentCaptureController {
    private static final Logger log = LoggerFactory.getLogger(PaymentCaptureController.class);
    private final PaymentCaptureService service;
    private final java.util.Optional<PaymentAuthorizationService.BusinessCalendar> calendar;

    public PaymentCaptureController(PaymentCaptureService service,
            java.util.Optional<PaymentAuthorizationService.BusinessCalendar> calendar) {
        this.service = service;
        this.calendar = calendar;
    }

    @PostMapping(path = "/api/transactions/{transactionId}/capture", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<DecisionResponse> capture(Authentication authentication, @RequestHeader HttpHeaders headers,
            @PathVariable String transactionId, @RequestBody CaptureRequest input) {
        var caller = switchCaller(authentication);
        var decision = service.capture(transactionId, input, caller.serviceId(), requestKey(headers),
                calendar.orElseThrow(() -> new IllegalStateException("Payment calendar unavailable")));
        log.info("Payment capture response transactionId={} correlationId={} status={}",
                traceId(transactionId), traceId(headers.getFirst("X-Correlation-ID")), decision.status());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(decision);
    }

    @ExceptionHandler(PaymentAuthorizationService.PaymentNotFound.class)
    ResponseEntity<ApiError> missing() {
        return ResponseEntity.status(404).cacheControl(CacheControl.noStore())
                .body(ApiError.of("NOT_FOUND", "Transaction introuvable"));
    }

    @ExceptionHandler({PaymentCaptureService.Conflict.class, LedgerEntryService.DuplicateLedgerOperationException.class})
    ResponseEntity<ApiError> conflict() {
        return ResponseEntity.status(409).cacheControl(CacheControl.noStore())
                .body(ApiError.of("CONFLICT", "Capture incompatible avec la transaction"));
    }

    @ExceptionHandler({IllegalStateException.class, DataAccessException.class, TransactionException.class})
    ResponseEntity<ApiError> unavailable() {
        return ResponseEntity.status(503).cacheControl(CacheControl.noStore())
                .body(ApiError.of("SERVICE_UNAVAILABLE", "Service temporairement indisponible"));
    }
}
