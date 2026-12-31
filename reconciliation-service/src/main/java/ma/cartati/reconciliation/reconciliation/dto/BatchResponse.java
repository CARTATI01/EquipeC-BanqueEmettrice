package ma.cartati.reconciliation.reconciliation.dto;

import java.util.UUID;
import ma.cartati.reconciliation.reconciliation.enums.ReconciliationBatchStatus;

public record BatchResponse(UUID batchId, String fileId, ReconciliationBatchStatus status) {}
