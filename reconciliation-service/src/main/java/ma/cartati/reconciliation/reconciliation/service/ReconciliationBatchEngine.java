package ma.cartati.reconciliation.reconciliation.service;

import java.time.LocalDate;
import java.util.UUID;

/** Synchronous engine contract executed by the background worker. */
public interface ReconciliationBatchEngine {
    void execute(Execution execution);

    record Execution(UUID batchId, UUID compensationFileId, String fileId, LocalDate businessDate) {}
}
