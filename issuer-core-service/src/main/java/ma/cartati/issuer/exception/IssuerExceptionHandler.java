package ma.cartati.issuer.exception;

import jakarta.servlet.http.HttpServletRequest;
import java.util.NoSuchElementException;
import ma.cartati.issuer.account.service.BankAccountService.OpeningRejected;
import ma.cartati.issuer.account.service.BankAccountService.OpeningUnavailable;
import ma.cartati.issuer.account.service.BankAccountReadException;
import ma.cartati.issuer.account.service.AccountStatusException;
import ma.cartati.issuer.card.service.CardIssuanceException;
import ma.cartati.issuer.card.service.CardReadException;
import ma.cartati.issuer.card.service.CardOppositionException;
import ma.cartati.issuer.card.service.CardClosureException;
import ma.cartati.issuer.card.recharge.RechargeRejection;
import ma.cartati.issuer.deposit.service.DepositRejection;
import ma.cartati.issuer.audit.service.AuditEventWriter.SuccessAuditUnavailable;
import ma.cartati.issuer.idempotency.service.IdempotencyService.IdempotencyConflictException;
import ma.cartati.issuer.identity.service.IdentityVerificationService.DecisionConflictException;
import ma.cartati.issuer.identity.service.IdentityVerificationService.InvalidTransitionException;
import ma.cartati.issuer.integration.UserServiceClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.transaction.CannotCreateTransactionException;

@RestControllerAdvice
public class IssuerExceptionHandler {

    @ExceptionHandler(ma.cartati.issuer.audit.controller.AuditEventController.AuditEventNotFound.class)
    ResponseEntity<ApiError> auditEventNotFound() {
        return error(HttpStatus.NOT_FOUND, "AUDIT_EVENT_NOT_FOUND", "Evenement d'audit introuvable");
    }

    private static final Logger log = LoggerFactory.getLogger(IssuerExceptionHandler.class);

    @ExceptionHandler({MethodArgumentNotValidException.class, HandlerMethodValidationException.class,
            MissingRequestHeaderException.class, MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class,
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

    @ExceptionHandler(OpeningRejected.class)
    ResponseEntity<ApiError> openingRejected(OpeningRejected failure) {
        return switch (failure.reason()) {
            case CLIENT_NOT_FOUND, TARGET_NOT_CLIENT -> clientNotFound();
            case CLIENT_NOT_ACTIVE -> error(HttpStatus.CONFLICT, "CLIENT_NOT_ACTIVE", "Client inactif");
            case IDENTITY_NOT_VERIFIED -> error(HttpStatus.CONFLICT, "IDENTITY_NOT_VERIFIED", "Identité non vérifiée");
        };
    }

    @ExceptionHandler(BankAccountReadException.class)
    ResponseEntity<ApiError> accountRead(BankAccountReadException failure) {
        return switch (failure.kind()) {
            case ACCOUNT_NOT_FOUND -> error(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", "Compte introuvable");
            case ACCOUNT_READ_UNAVAILABLE -> error(HttpStatus.SERVICE_UNAVAILABLE, "ACCOUNT_READ_UNAVAILABLE",
                    "Consultation temporairement indisponible");
        };
    }

    @ExceptionHandler(DepositRejection.class)
    ResponseEntity<ApiError> depositRejected(DepositRejection failure) {
        return error(failure.status(), failure.code(), failure.getMessage());
    }

    @ExceptionHandler(CardIssuanceException.class)
    ResponseEntity<ApiError> cardIssuance(CardIssuanceException failure) {
        return error(failure.reason().status(), failure.reason().name(), failure.getMessage());
    }

    @ExceptionHandler(CardReadException.class)
    ResponseEntity<ApiError> cardRead(CardReadException failure) {
        return error(failure.status(), failure.code().name(), failure.getMessage());
    }

    @ExceptionHandler(CardOppositionException.class)
    ResponseEntity<ApiError> cardOpposition(CardOppositionException failure) {
        return error(failure.status(), failure.code().name(), failure.getMessage());
    }

    @ExceptionHandler(CardClosureException.class)
    ResponseEntity<ApiError> cardClosure(CardClosureException failure) {
        return error(failure.status(), failure.code().name(), failure.getMessage());
    }

    @ExceptionHandler(RechargeRejection.class)
    ResponseEntity<ApiError> rechargeRejected(RechargeRejection failure) {
        return error(failure.status(), failure.code().name(), failure.getMessage());
    }

    @ExceptionHandler(AccountStatusException.class)
    ResponseEntity<ApiError> accountStatus(AccountStatusException failure) {
        return error(HttpStatus.valueOf(failure.getStatusCode().value()), failure.code().name(), failure.getReason());
    }

    @ExceptionHandler(OpeningUnavailable.class)
    ResponseEntity<ApiError> openingUnavailable() {
        return securityError(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @ExceptionHandler({SuccessAuditUnavailable.class, CannotCreateTransactionException.class})
    ResponseEntity<ApiError> auditUnavailable() {
        return error(HttpStatus.SERVICE_UNAVAILABLE, "ACCOUNT_OPERATION_UNAVAILABLE", "Opération temporairement indisponible");
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    ResponseEntity<ApiError> notAcceptable() {
        return error(HttpStatus.NOT_ACCEPTABLE, "NOT_ACCEPTABLE", "Format de réponse non disponible");
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ApiError> unsupportedMediaType() {
        return error(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", "Type de contenu non pris en charge");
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

    @ExceptionHandler(ma.cartati.issuer.card.service.CardRevealException.class)
    ResponseEntity<ApiError> cardRevealFailure(ma.cartati.issuer.card.service.CardRevealException failure) {
        return error(failure.status(), failure.getMessage(), failure.status().getReasonPhrase());
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiError> persistenceFailure(DataAccessException failure, HttpServletRequest request) {
        var path = request.getRequestURI().substring(request.getContextPath().length());
        if (path.startsWith("/api/clients/") && path.endsWith("/identity")) {
            log.warn("Identity verification persistence failure: type={}", failure.getClass().getSimpleName());
            return error(HttpStatus.INTERNAL_SERVER_ERROR, "IDENTITY_PERSISTENCE_ERROR", "Erreur interne de persistance");
        }
        if (failure instanceof DataAccessResourceFailureException || failure instanceof TransientDataAccessResourceException) {
            return auditUnavailable();
        }
        return unexpected(failure);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> unexpected(Exception failure) {
        if (failure instanceof ErrorResponse framework && framework.getStatusCode().is4xxClientError()
                && framework.getStatusCode() instanceof HttpStatus status) {
            return error(status, status.name(), "Requête non traitée");
        }
        log.warn("Unexpected API failure: type={}", failure.getClass().getSimpleName());
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Erreur interne");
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
                .contentType(MediaType.APPLICATION_JSON)
                .body(ApiError.of(code, message));
    }
}
