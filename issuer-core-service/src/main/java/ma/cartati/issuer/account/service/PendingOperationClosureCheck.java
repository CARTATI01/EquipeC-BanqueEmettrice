package ma.cartati.issuer.account.service;

import java.util.UUID;

public interface PendingOperationClosureCheck {
    /** Runs under the account root lock and includes pending operations without a reservation. */
    ClosureCheckResult checkPendingOperations(UUID accountId);
}
