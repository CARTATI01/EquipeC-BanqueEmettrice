package ma.cartati.issuer.card.jwe;

public final class JweRejectedException extends RuntimeException {
    JweRejectedException() {
        super("Invalid card encryption envelope");
    }
}
