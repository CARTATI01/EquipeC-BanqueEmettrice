package ma.cartati.issuer.account.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Safe failure for account readings, using the same Spring status mechanism as User Service failures. */
public final class BankAccountReadException extends ResponseStatusException {
    private final Kind kind;

    BankAccountReadException(Kind kind) {
        super(kind.status, kind.message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }

    public enum Kind {
        ACCOUNT_NOT_FOUND(HttpStatus.NOT_FOUND, "Compte introuvable"),
        ACCOUNT_READ_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Consultation temporairement indisponible");

        private final HttpStatus status;
        private final String message;

        Kind(HttpStatus status, String message) {
            this.status = status;
            this.message = message;
        }
    }
}
