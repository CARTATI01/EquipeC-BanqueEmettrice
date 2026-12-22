package ma.cartati.issuer.account.service;

import java.util.UUID;

public interface LinkedCardClosureCheck {
    /** Runs under the account root lock. Only linked classic and virtual cards can block closure. */
    ClosureCheckResult checkLinkedCards(UUID accountId);
}
