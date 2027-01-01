package ma.cartati.reconciliation.reconciliation.service;

import java.time.Instant;
import ma.cartati.reconciliation.compensation.enums.CompensationFileStatus;
import ma.cartati.reconciliation.integration.client.IssuerLedgerClient;
import ma.cartati.reconciliation.reconciliation.enums.ReconciliationBatchStatus;
import ma.cartati.reconciliation.reconciliation.repository.ReconciliationBatchRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@ConditionalOnProperty(name = "reconciliation.engine.enabled", havingValue = "true")
public class LedgerReconciliationBatchEngine implements ReconciliationBatchEngine {
    private final IssuerLedgerClient ledger;
    private final ReconciliationBatchRepository batches;
    private final ReconciliationClassification classification;
    private final TransactionTemplate transaction;

    public LedgerReconciliationBatchEngine(IssuerLedgerClient ledger, ReconciliationBatchRepository batches,
            ReconciliationClassification classification, PlatformTransactionManager transactions) {
        this.ledger = ledger;
        this.batches = batches;
        this.classification = classification;
        this.transaction = new TransactionTemplate(transactions);
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public void execute(Execution execution) {
        // A failed ledger request must never be treated as an empty business day.
        var entries = ledger.read(execution.businessDate(), execution.batchId().toString(), null);
        transaction.executeWithoutResult(tx -> {
            var batch = batches.findLockedById(execution.batchId()).orElseThrow();
            var file = batch.getFile();
            if (batch.getStatus() != ReconciliationBatchStatus.RUNNING
                    || file.getStatus() != CompensationFileStatus.VALIDATED
                    || !file.getId().equals(execution.compensationFileId())
                    || !file.getFileId().equals(execution.fileId())
                    || !file.getBusinessDate().equals(execution.businessDate())) {
                throw new IllegalStateException("Inconsistent reconciliation execution");
            }
            classification.classify(batch.getId(), execution.businessDate(), entries, Instant.now());
        });
    }
}
