package ma.cartati.reconciliation.reconciliation.service;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import ma.cartati.reconciliation.reconciliation.entity.LedgerSnapshot;
import ma.cartati.reconciliation.reconciliation.enums.ReconciliationBatchStatus;
import ma.cartati.reconciliation.reconciliation.repository.ReconciliationBatchRepository;
import ma.cartati.reconciliation.report.service.ReportGenerator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReconciliationClassification {
    private final ReconciliationBatchRepository batches;
    private final ReconciliationMatcher matcher;
    private final EntityManager entities;

    public ReconciliationClassification(ReconciliationBatchRepository batches, ReconciliationMatcher matcher,
                                        EntityManager entities) {
        this.batches = batches;
        this.matcher = matcher;
        this.entities = entities;
    }

    // The caller commits reports and observations together.
    @Transactional(propagation = Propagation.MANDATORY)
    public ReconciliationMatcher.Comparison classify(UUID batchId, LocalDate ledgerDay,
                                                       List<LedgerSnapshot> completeLedger, Instant recordedAt) {
        var batch = batches.findById(batchId).orElseThrow();
        if (batch.getStatus() != ReconciliationBatchStatus.RUNNING) {
            throw new IllegalStateException("Classification requires a running batch");
        }
        var comparison = matcher.compare(batch, ledgerDay, completeLedger, recordedAt);
        comparison.results().forEach(entities::persist);
        comparison.discrepancies().forEach(entities::persist);
        ReportGenerator.generate(batch, comparison, recordedAt).forEach(entities::persist);
        return comparison;
    }
}
