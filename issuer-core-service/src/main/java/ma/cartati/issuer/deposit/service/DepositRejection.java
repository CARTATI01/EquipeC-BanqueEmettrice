package ma.cartati.issuer.deposit.service;

import org.springframework.http.HttpStatus;

public final class DepositRejection extends RuntimeException {
    private final Code code;

    DepositRejection(Code code) {
        super(code.message);
        this.code = code;
    }

    public String code() { return code.name(); }
    public HttpStatus status() { return code.status; }

    enum Code {
        ACCOUNT_NOT_FOUND(HttpStatus.NOT_FOUND, "Compte introuvable"),
        ACCOUNT_BLOCKED(HttpStatus.CONFLICT, "Compte bloqué"),
        ACCOUNT_CLOSED(HttpStatus.CONFLICT, "Compte clôturé"),
        DEPOSIT_BALANCE_LIMIT_EXCEEDED(HttpStatus.CONFLICT, "Limite du solde dépassée");

        private final HttpStatus status;
        private final String message;

        Code(HttpStatus status, String message) {
            this.status = status;
            this.message = message;
        }
    }
}
