package ma.cartati.reconciliation.security;

/** Port for the future approved B-C authentication adapter. */
public interface CompensationSwitchAuthenticator {
    Result authenticate(String bearer);

    enum Result { AUTHORIZED, INVALID, FORBIDDEN }
}
