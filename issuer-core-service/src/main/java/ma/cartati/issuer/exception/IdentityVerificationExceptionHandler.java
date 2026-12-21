package ma.cartati.issuer.exception;

import java.util.NoSuchElementException;
import ma.cartati.issuer.idempotency.service.IdempotencyService.IdempotencyConflictException;
import ma.cartati.issuer.identity.controller.IdentityVerificationController;
import ma.cartati.issuer.identity.service.IdentityVerificationService.DecisionConflictException;
import ma.cartati.issuer.identity.service.IdentityVerificationService.InvalidTransitionException;
import ma.cartati.issuer.integration.UserServiceClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = IdentityVerificationController.class)
class IdentityVerificationExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(IdentityVerificationExceptionHandler.class);

    @ExceptionHandler({MethodArgumentNotValidException.class, HandlerMethodValidationException.class,
            MissingRequestHeaderException.class, MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class,
            IllegalArgumentException.class})
    ResponseEntity<ApiError> invalidRequest() {
        return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Requête invalide");
    }

    @ExceptionHandler(AuthenticationCredentialsNotFoundException.class)
    ResponseEntity<ApiError> unauthenticated() {
        return securityError(HttpStatus.UNAUTHORIZED);
    }

    @ExceptionHandler({SecurityException.class, AccessDeniedException.class})
    ResponseEntity<ApiError> forbidden() {
        return securityError(HttpStatus.FORBIDDEN);
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<ApiError> clientNotFound() {
        return error(HttpStatus.NOT_FOUND, "CLIENT_NOT_FOUND", "Client introuvable");
    }

    @ExceptionHandler(InvalidTransitionException.class)
    ResponseEntity<ApiError> invalidTransition() {
        return error(HttpStatus.CONFLICT, "INVALID_IDENTITY_TRANSITION", "Transition de vérification interdite");
    }

    @ExceptionHandler(DecisionConflictException.class)
    ResponseEntity<ApiError> concurrentDecision() {
        return error(HttpStatus.CONFLICT, "IDENTITY_DECISION_CONFLICT", "Décision concurrente");
    }

    @ExceptionHandler(IdempotencyConflictException.class)
    ResponseEntity<ApiError> idempotencyConflict() {
        return error(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", "Clé réutilisée pour une demande différente");
    }

    @ExceptionHandler(UserServiceClient.Failure.class)
    ResponseEntity<ApiError> userServiceFailure(UserServiceClient.Failure failure) {
        return switch (failure.getStatusCode().value()) {
            case 401 -> securityError(HttpStatus.UNAUTHORIZED);
            case 403 -> securityError(HttpStatus.FORBIDDEN);
            default -> securityError(HttpStatus.SERVICE_UNAVAILABLE);
        };
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiError> persistenceFailure(DataAccessException failure) {
        log.warn("Identity verification persistence failure: type={}", failure.getClass().getSimpleName());
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "IDENTITY_PERSISTENCE_ERROR", "Erreur interne de persistance");
    }

    private ResponseEntity<ApiError> securityError(HttpStatus status) {
        var response = ResponseEntity.status(status).header(HttpHeaders.CACHE_CONTROL, "no-store");
        if (status == HttpStatus.UNAUTHORIZED) {
            response.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        return response.body(ApiError.securityOrAvailability(status));
    }

    private ResponseEntity<ApiError> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(ApiError.of(code, message));
    }
}
