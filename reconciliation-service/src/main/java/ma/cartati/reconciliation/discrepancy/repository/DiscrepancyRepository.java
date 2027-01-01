package ma.cartati.reconciliation.discrepancy.repository;

import java.util.Optional;
import java.util.UUID;
import ma.cartati.reconciliation.discrepancy.entity.Discrepancy;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.repository.Repository;

public interface DiscrepancyRepository extends Repository<Discrepancy, UUID> {
    Discrepancy saveAndFlush(Discrepancy entity);
    Optional<Discrepancy> findById(UUID id);
    Slice<Discrepancy> findByResult_Batch_IdOrderByIdAsc(UUID batchId, Pageable page);
}
