package ma.cartati.issuer.card.service;

import org.springframework.http.HttpStatus;

public final class CardClosureException extends RuntimeException {
    public enum Code {
        CARD_NOT_FOUND(HttpStatus.NOT_FOUND, "Carte introuvable"),
        CARD_ALREADY_CLOSED(HttpStatus.CONFLICT, "Carte déjà clôturée"),
        CARD_NOT_CLOSABLE(HttpStatus.CONFLICT, "État de carte incompatible avec la clôture"),
        CARD_HAS_PENDING_OPERATIONS(HttpStatus.CONFLICT, "Carte avec opérations non finalisées"),
        PREPAID_BALANCE_NOT_ACTIVE(HttpStatus.CONFLICT, "Provision prépayée inactive"),
        PREPAID_BALANCE_HAS_RESERVATIONS(HttpStatus.CONFLICT, "Provision avec réservations actives"),
        CARD_CLOSURE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Clôture temporairement indisponible");

        private final HttpStatus status;
        private final String message;

        Code(HttpStatus status, String message) {
            this.status = status;
            this.message = message;
        }
    }

    private final Code code;

    CardClosureException(Code code) {
        super(code.message);
        this.code = code;
    }

    public Code code() { return code; }
    public HttpStatus status() { return code.status; }
}
