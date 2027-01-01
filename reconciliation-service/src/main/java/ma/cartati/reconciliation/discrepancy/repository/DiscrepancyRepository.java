package ma.cartati.reconciliation.discrepancy.repository;

import java.util.Optional;
import java.util.List;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import java.util.UUID;
import ma.cartati.reconciliation.discrepancy.entity.Discrepancy;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.repository.Repository;

public interface DiscrepancyRepository extends Repository<Discrepancy, UUID> {
    @EntityGraph(attributePaths = {"result", "result.entry"})
    List<Discrepancy> findAllByResult_Batch_IdOrderByIdAsc(UUID batchId);
    Discrepancy saveAndFlush(Discrepancy entity);
    Optional<Discrepancy> findById(UUID id);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Discrepancy> findLockedById(UUID id);
    Slice<Discrepancy> findByResult_Batch_IdOrderByIdAsc(UUID batchId, Pageable page);
}
