package ma.cartati.reconciliation.report.repository;

import java.util.Optional;
import java.util.List;
import java.util.UUID;
import ma.cartati.reconciliation.report.entity.ReconciliationReport;
import org.springframework.data.repository.Repository;

public interface ReconciliationReportRepository extends Repository<ReconciliationReport, UUID> {
    List<ReconciliationReport> findTop2ByBatch_IdOrderByCurrencyAsc(UUID batchId);
    ReconciliationReport saveAndFlush(ReconciliationReport entity);
    Optional<ReconciliationReport> findById(UUID id);
    Optional<ReconciliationReport> findByBatch_IdAndCurrency(UUID batchId, String currency);
}
