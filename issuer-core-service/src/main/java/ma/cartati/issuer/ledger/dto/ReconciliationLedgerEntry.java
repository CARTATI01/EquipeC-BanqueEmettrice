package ma.cartati.issuer.ledger.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.ledger.enums.LedgerDirection;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;

public record ReconciliationLedgerEntry(String operationId, LedgerEntryType type, LedgerDirection direction,
        long amount, String currency, @JsonFormat(shape = JsonFormat.Shape.STRING) Instant createdAt,
        String transactionId, UUID fundingSourceId,
        TransactionStatus transactionStatus) {
    public enum TransactionStatus { CAPTUREE, REMBOURSEE }
}
