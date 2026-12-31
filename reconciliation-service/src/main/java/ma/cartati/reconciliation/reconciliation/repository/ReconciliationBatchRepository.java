package ma.cartati.reconciliation.reconciliation.repository;

import java.util.Optional;
import java.util.UUID;
import ma.cartati.reconciliation.reconciliation.entity.ReconciliationBatch;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.repository.Repository;

public interface ReconciliationBatchRepository extends Repository<ReconciliationBatch, UUID> {
    ReconciliationBatch save(ReconciliationBatch batch);
    Optional<ReconciliationBatch> findById(UUID id);
    Slice<ReconciliationBatch> findByFile_FileIdOrderByCreatedAtDescIdDesc(String fileId, Pageable page);
}
