package ma.cartati.reconciliation.reconciliation.repository;

import java.util.Optional;
import java.util.UUID;
import ma.cartati.reconciliation.reconciliation.entity.ReconciliationResult;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.repository.Repository;

public interface ReconciliationResultRepository extends Repository<ReconciliationResult, UUID> {
    ReconciliationResult saveAndFlush(ReconciliationResult entity);
    Optional<ReconciliationResult> findById(UUID id);
    Slice<ReconciliationResult> findByBatch_IdOrderByIdAsc(UUID batchId, Pageable page);
}
