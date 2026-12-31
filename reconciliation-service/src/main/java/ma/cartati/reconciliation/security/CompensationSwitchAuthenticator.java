package ma.cartati.reconciliation.security;

/** Port for B-C authentication. */
public interface CompensationSwitchAuthenticator {
    Result authenticate(String bearer);

    enum Result { AUTHORIZED, INVALID, FORBIDDEN }
}
