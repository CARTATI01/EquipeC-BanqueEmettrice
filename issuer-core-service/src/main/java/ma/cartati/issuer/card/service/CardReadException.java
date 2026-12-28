package ma.cartati.issuer.card.service;

import org.springframework.http.HttpStatus;

public final class CardReadException extends RuntimeException {
    public enum Code {
        CARD_NOT_FOUND(HttpStatus.NOT_FOUND, "Carte introuvable"),
        CARD_READ_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Consultation temporairement indisponible");

        private final HttpStatus status;
        private final String message;

        Code(HttpStatus status, String message) {
            this.status = status;
            this.message = message;
        }
    }

    private final Code code;

    CardReadException(Code code) {
        super(code.message);
        this.code = code;
    }

    public Code code() { return code; }
    public HttpStatus status() { return code.status; }
}
