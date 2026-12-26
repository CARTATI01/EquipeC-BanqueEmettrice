package ma.cartati.issuer.funding.repository;

import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.funding.entity.FundingSource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

interface FundingSourceLocking {

    /**
     * Locks the root row before loading the source in the caller's READ COMMITTED write transaction.
     * The source must not already be managed or referenced by a proxy in this persistence context.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    Optional<FundingSource> findByIdForUpdate(UUID id);

    /** True only for the managed instance obtained from the current transaction's write lock. */
    boolean isLockedForUpdate(FundingSource source);
}
