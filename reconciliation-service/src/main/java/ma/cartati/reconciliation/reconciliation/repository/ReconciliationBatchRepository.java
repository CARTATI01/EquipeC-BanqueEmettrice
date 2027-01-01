package ma.cartati.reconciliation.reconciliation.repository;

import java.util.Optional;
import java.util.Collection;
import java.util.UUID;
import ma.cartati.reconciliation.reconciliation.entity.ReconciliationBatch;
import ma.cartati.reconciliation.reconciliation.enums.ReconciliationBatchStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.repository.Repository;

public interface ReconciliationBatchRepository extends Repository<ReconciliationBatch, UUID> {
    ReconciliationBatch save(ReconciliationBatch batch);
    ReconciliationBatch saveAndFlush(ReconciliationBatch batch);
    boolean existsByFile_IdAndStatusIn(UUID fileId, Collection<ReconciliationBatchStatus> statuses);
    Optional<ReconciliationBatch> findById(UUID id);
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    Optional<ReconciliationBatch> findLockedById(UUID id);
    Slice<ReconciliationBatch> findByFile_FileIdOrderByCreatedAtDescIdDesc(String fileId, Pageable page);
}
