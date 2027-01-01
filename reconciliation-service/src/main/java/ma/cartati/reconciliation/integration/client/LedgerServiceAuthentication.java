package ma.cartati.reconciliation.integration.client;

import org.springframework.http.HttpHeaders;

/** Reserved for the common platform's service identity. Never forward a user's credentials. */
@FunctionalInterface
public interface LedgerServiceAuthentication {
    void apply(HttpHeaders headers);
}
