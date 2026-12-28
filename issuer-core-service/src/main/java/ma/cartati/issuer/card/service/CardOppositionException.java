package ma.cartati.issuer.card.service;

import org.springframework.http.HttpStatus;

public final class CardOppositionException extends RuntimeException {
    public enum Code {
        CARD_NOT_FOUND(HttpStatus.NOT_FOUND, "Carte introuvable"),
        CARD_ALREADY_BLOCKED(HttpStatus.CONFLICT, "Carte déjà opposée"),
        CARD_EXPIRED(HttpStatus.CONFLICT, "Carte expirée"),
        CARD_NOT_ACTIVE(HttpStatus.CONFLICT, "Carte inactive"),
        CARD_OPPOSITION_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Opposition temporairement indisponible");

        private final HttpStatus status;
        private final String message;

        Code(HttpStatus status, String message) {
            this.status = status;
            this.message = message;
        }
    }

    private final Code code;

    CardOppositionException(Code code) {
        super(code.message);
        this.code = code;
    }

    public Code code() { return code; }
    public HttpStatus status() { return code.status; }
}
