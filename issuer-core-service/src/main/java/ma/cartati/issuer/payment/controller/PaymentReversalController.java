package ma.cartati.issuer.payment.controller;

import static ma.cartati.issuer.payment.controller.PaymentAuthorizationController.requestKey;
import static ma.cartati.issuer.payment.controller.PaymentAuthorizationController.switchCaller;
import static ma.cartati.issuer.payment.controller.PaymentAuthorizationController.traceId;

import ma.cartati.issuer.exception.ApiError;
import ma.cartati.issuer.payment.dto.request.ReversalRequest;
import ma.cartati.issuer.payment.dto.response.DecisionResponse;
import ma.cartati.issuer.payment.service.PaymentAuthorizationService;
import ma.cartati.issuer.payment.service.PaymentReversalService;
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
public class PaymentReversalController {
    private static final Logger log = LoggerFactory.getLogger(PaymentReversalController.class);
    private final PaymentReversalService service;
    private final java.util.Optional<PaymentAuthorizationService.BusinessCalendar> calendar;

    public PaymentReversalController(PaymentReversalService service,
            java.util.Optional<PaymentAuthorizationService.BusinessCalendar> calendar) {
        this.service = service;
        this.calendar = calendar;
    }

    @PostMapping(path = "/api/transactions/{transactionId}/reversal", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<DecisionResponse> reverse(Authentication authentication, @RequestHeader HttpHeaders headers,
            @PathVariable String transactionId, @RequestBody ReversalRequest input) {
        var caller = switchCaller(authentication);
        var decision = service.reverse(transactionId, input, caller.serviceId(), requestKey(headers),
                calendar.orElseThrow(() -> new IllegalStateException("Payment calendar unavailable")));
        log.info("Payment reversal response transactionId={} correlationId={} status={}",
                traceId(transactionId), traceId(headers.getFirst("X-Correlation-ID")), decision.status());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(decision);
    }

    @ExceptionHandler(PaymentReversalService.Conflict.class)
    ResponseEntity<ApiError> conflict() {
        return ResponseEntity.status(409).cacheControl(CacheControl.noStore())
                .body(ApiError.of("CONFLICT", "Annulation incompatible avec la transaction"));
    }

    @ExceptionHandler({IllegalStateException.class, DataAccessException.class, TransactionException.class})
    ResponseEntity<ApiError> unavailable() {
        return ResponseEntity.status(503).cacheControl(CacheControl.noStore())
                .body(ApiError.of("SERVICE_UNAVAILABLE", "Service temporairement indisponible"));
    }
}
