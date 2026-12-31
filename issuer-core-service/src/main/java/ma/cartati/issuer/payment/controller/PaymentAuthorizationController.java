package ma.cartati.issuer.payment.controller;

import io.swagger.v3.oas.annotations.Hidden;
import java.util.Optional;
import java.util.regex.Pattern;
import ma.cartati.issuer.card.jwe.JweRejectedException;
import ma.cartati.issuer.exception.ApiError;
import ma.cartati.issuer.payment.dto.request.AuthorizationRequest;
import ma.cartati.issuer.payment.dto.request.OtpRequest;
import ma.cartati.issuer.payment.service.PaymentOtpService;
import ma.cartati.issuer.payment.dto.response.DecisionResponse;
import ma.cartati.issuer.payment.service.PaymentAuthorizationService;
import ma.cartati.issuer.payment.service.PaymentAuthorizationService.BusinessCalendar;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** External API restricted to the authenticated Switch. */
@Hidden
@RestController
public class PaymentAuthorizationController {
    private static final Logger log = LoggerFactory.getLogger(PaymentAuthorizationController.class);
    private static final Pattern TRACE_ID = Pattern.compile("[A-Za-z0-9_:-]{1,128}");
    private static final Pattern CARD_NUMBER = Pattern.compile("(?:[0-9]-?){12,}");
    private final PaymentAuthorizationService service;
    private final Optional<BusinessCalendar> calendar;

    public PaymentAuthorizationController(PaymentAuthorizationService service, Optional<BusinessCalendar> calendar) {
        this.service = service;
        this.calendar = calendar;
    }

    /** Only a trusted interservice authentication provider may supply this principal. */
    public record SwitchPrincipal(String serviceId) {}

    @PostMapping(path = "/api/authorizations", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<DecisionResponse> authorize(Authentication authentication,
            @RequestHeader HttpHeaders headers, @RequestBody AuthorizationRequest request) {
        var caller = switchCaller(authentication);
        var decision = service.authorize(request, caller.serviceId(), requestKey(headers),
                calendar.orElseThrow(() -> new IllegalStateException("Payment calendar unavailable")));
        log.info("Payment authorization response transactionId={} correlationId={} status={}",
                traceId(decision.transactionId()), traceId(headers.getFirst("X-Correlation-ID")), decision.status());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(decision);
    }

    @PostMapping(path = "/api/authorizations/{transactionId}/otp", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<DecisionResponse> confirmOtp(Authentication authentication,
            @RequestHeader HttpHeaders headers, @PathVariable String transactionId, @RequestBody OtpRequest input) {
        try (input) {
            var caller = switchCaller(authentication);
            var decision = service.confirmOtp(transactionId, input, caller.serviceId(), requestKey(headers),
                    calendar.orElseThrow(() -> new IllegalStateException("Payment calendar unavailable")));
            log.info("Payment confirmation response transactionId={} correlationId={} status={}",
                    traceId(decision.transactionId()), traceId(headers.getFirst("X-Correlation-ID")), decision.status());
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(decision);
        }
    }

    private static SwitchPrincipal switchCaller(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof SwitchPrincipal caller)
                || caller.serviceId() == null || caller.serviceId().isBlank()) {
            throw new AccessDeniedException("Switch authentication required");
        }
        return caller;
    }

    private static String requestKey(HttpHeaders headers) {
        String key = required(headers, "Idempotency-Key");
        required(headers, "X-Correlation-ID");
        if (key.length() < 16 || key.length() > 128) {
            throw new IllegalArgumentException("Invalid idempotency key");
        }
        return key;
    }

    // Only filter log output. Keep the identifiers unchanged in the business request and response.
    static String traceId(String value) {
        if (value == null || !TRACE_ID.matcher(value).matches() || value.matches("[0-9]{3,6}")) {
            return "[redacted]";
        }
        if (value.matches("(?i)[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")) {
            return value;
        }
        return CARD_NUMBER.matcher(value).find() ? "[redacted]" : value;
    }

    private static String required(HttpHeaders headers, String name) {
        var values = headers.get(name);
        if (values == null || values.size() != 1 || values.getFirst().isBlank()) {
            throw new IllegalArgumentException("Invalid request header");
        }
        return values.getFirst();
    }

    @ExceptionHandler(PaymentOtpService.Conflict.class)
    ResponseEntity<ApiError> unavailableChallenge() {
        return ResponseEntity.status(409).cacheControl(CacheControl.noStore())
                .body(ApiError.of("CONFLICT", "Confirmation indisponible"));
    }

    @ExceptionHandler(PaymentAuthorizationService.PaymentNotFound.class)
    ResponseEntity<ApiError> missingPayment() {
        return ResponseEntity.status(404).cacheControl(CacheControl.noStore())
                .body(ApiError.of("NOT_FOUND", "Transaction introuvable"));
    }

    @ExceptionHandler(PaymentAuthorizationService.SingleUseConflict.class)
    ResponseEntity<ApiError> singleUseConflict() {
        return ResponseEntity.status(409).cacheControl(CacheControl.noStore())
                .body(ApiError.of("CONFLICT", "Carte à usage unique déjà réservée ou utilisée"));
    }

    @ExceptionHandler(JweRejectedException.class)
    ResponseEntity<ApiError> invalidEnvelope() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(ApiError.of("INVALID_REQUEST", "Requête invalide"));
    }

    @ExceptionHandler({NoSuchBeanDefinitionException.class, IllegalStateException.class,
            UnsupportedOperationException.class, DataAccessException.class, TransactionException.class})
    ResponseEntity<ApiError> unavailable() {
        return ResponseEntity.status(503).cacheControl(CacheControl.noStore())
                .body(ApiError.of("SERVICE_UNAVAILABLE", "Service temporairement indisponible"));
    }

    @ExceptionHandler(PaymentAuthorizationService.InstrumentUnavailable.class)
    ResponseEntity<ApiError> missingInstrument() {
        return ResponseEntity.status(404).cacheControl(CacheControl.noStore())
                .body(ApiError.of("NOT_FOUND", "Instrument de paiement indisponible"));
    }
}
