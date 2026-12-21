package ma.cartati.issuer.funding.repository;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.funding.entity.FundingSource;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

public interface FundingSourceRepository extends Repository<FundingSource, UUID> {

    Optional<FundingSource> findById(UUID id);

    /**
     * Loads the source with a write lock inside the caller's existing write transaction.
     * The caller must keep that transaction open through validation and persistence.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select source from FundingSource source where source.id = :id")
    Optional<FundingSource> findByIdForUpdate(@Param("id") UUID id);
}
