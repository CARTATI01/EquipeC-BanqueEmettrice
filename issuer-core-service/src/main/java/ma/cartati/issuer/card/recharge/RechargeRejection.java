package ma.cartati.issuer.card.recharge;

import org.springframework.http.HttpStatus;

public final class RechargeRejection extends RuntimeException {
    public enum Code {
        CARD_NOT_FOUND(HttpStatus.NOT_FOUND, "Carte prépayée introuvable"),
        CARD_NOT_ACTIVE(HttpStatus.CONFLICT, "Carte prépayée inactive"),
        CARD_EXPIRED(HttpStatus.CONFLICT, "Carte prépayée expirée"),
        PREPAID_BALANCE_NOT_ACTIVE(HttpStatus.CONFLICT, "Provision prépayée inactive"),
        PREPAID_PROVISION_LIMIT_EXCEEDED(HttpStatus.CONFLICT, "Provision maximale dépassée"),
        RECHARGE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Recharge temporairement indisponible");

        private final HttpStatus status;
        private final String message;

        Code(HttpStatus status, String message) {
            this.status = status;
            this.message = message;
        }
    }

    private final Code code;

    RechargeRejection(Code code) {
        super(code.message);
        this.code = code;
    }

    public Code code() { return code; }
    public HttpStatus status() { return code.status; }
}
