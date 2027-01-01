package ma.cartati.issuer.ledger.dto.response;

import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.ledger.enums.LedgerDirection;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;

public record ReconciliationLedgerEntry(String operationId, String transactionId, LedgerEntryType type,
        LedgerDirection direction, long amount, String currency, Instant createdAt, UUID fundingSourceId,
        Status transactionStatus) {
    public enum Status { CAPTUREE, REMBOURSEE }
}
