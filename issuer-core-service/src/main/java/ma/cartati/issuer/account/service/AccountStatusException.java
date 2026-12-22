package ma.cartati.issuer.account.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public final class AccountStatusException extends ResponseStatusException {
    private final Code code;

    AccountStatusException(Code code) {
        super(code.status, code.message);
        this.code = code;
    }

    public Code code() {
        return code;
    }

    public enum Code {
        ACCOUNT_ALREADY_BLOCKED(HttpStatus.CONFLICT, "Compte déjà bloqué"),
        ACCOUNT_ALREADY_ACTIVE(HttpStatus.CONFLICT, "Compte déjà actif"),
        ACCOUNT_CLOSED(HttpStatus.CONFLICT, "Compte clôturé"),
        ACCOUNT_BLOCKED(HttpStatus.CONFLICT, "Compte bloqué"),
        ACCOUNT_HAS_RESERVATIONS(HttpStatus.CONFLICT, "Le compte comporte des réservations"),
        ACCOUNT_BALANCE_NOT_ZERO(HttpStatus.CONFLICT, "Le solde comptable doit être nul"),
        ACCOUNT_HAS_USABLE_CARDS(HttpStatus.CONFLICT, "Des cartes liées doivent être clôturées"),
        ACCOUNT_HAS_PENDING_OPERATIONS(HttpStatus.CONFLICT, "Des opérations sont en cours"),
        ACCOUNT_OPERATION_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Opération temporairement indisponible");

        private final HttpStatus status;
        private final String message;

        Code(HttpStatus status, String message) {
            this.status = status;
            this.message = message;
        }
    }
}
