package ma.cartati.issuer.card.service;

import org.springframework.http.HttpStatus;

public final class CardRevealException extends RuntimeException {
    private final HttpStatus status;

    public CardRevealException(HttpStatus status, String code) {
        super(code);
        this.status = status;
    }

    public HttpStatus status() { return status; }
}
