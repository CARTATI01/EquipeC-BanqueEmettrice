package ma.cartati.issuer.card.service;

import org.springframework.http.HttpStatus;

public final class CardIssuanceException extends RuntimeException {

    public enum Reason {
        ACCOUNT_NOT_FOUND(HttpStatus.NOT_FOUND, "Compte introuvable"),
        ACCOUNT_NOT_ACTIVE(HttpStatus.CONFLICT, "Compte inactif"),
        CLIENT_NOT_FOUND(HttpStatus.NOT_FOUND, "Client introuvable"),
        CLIENT_NOT_ACTIVE(HttpStatus.CONFLICT, "Client inactif"),
        IDENTITY_NOT_VERIFIED(HttpStatus.CONFLICT, "Identité non vérifiée"),
        IDENTITY_REJECTED(HttpStatus.CONFLICT, "Vérification d’identité rejetée"),
        INVALID_REQUEST(HttpStatus.BAD_REQUEST, "Niveau d’identification incompatible"),
        INVALID_VIRTUAL_REQUEST(HttpStatus.BAD_REQUEST, "Budget ou validité de carte virtuelle invalide"),
        VIRTUAL_BUDGET_EXCEEDS_AVAILABLE_BALANCE(HttpStatus.CONFLICT, "Budget supérieur au solde disponible"),
        PREPAID_CARD_ALREADY_EXISTS(HttpStatus.CONFLICT, "Une carte prépayée non clôturée existe déjà"),
        CARD_ISSUANCE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Émission temporairement indisponible");

        private final HttpStatus status;
        private final String message;

        Reason(HttpStatus status, String message) {
            this.status = status;
            this.message = message;
        }

        public HttpStatus status() {
            return status;
        }
    }

    private final Reason reason;

    public CardIssuanceException(Reason reason) {
        super(reason.message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
