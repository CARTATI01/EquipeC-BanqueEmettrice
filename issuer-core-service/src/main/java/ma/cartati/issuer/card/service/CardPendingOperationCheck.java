package ma.cartati.issuer.card.service;

import java.util.UUID;
import ma.cartati.issuer.account.service.ClosureCheckResult;

/** Checks this card under the funding source lock held by the caller. */
public interface CardPendingOperationCheck {
    ClosureCheckResult checkPendingOperations(UUID cardId);
}
