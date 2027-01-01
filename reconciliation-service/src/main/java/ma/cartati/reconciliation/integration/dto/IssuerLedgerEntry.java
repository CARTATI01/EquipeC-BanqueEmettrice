package ma.cartati.reconciliation.integration.dto;

import java.time.Instant;

public record IssuerLedgerEntry(String operationId, String transactionId, Type type, Direction direction,
        long amount, String currency, Instant createdAt, String accountId, String fundingSourceId,
        String cardId, Status transactionStatus) {
    public enum Type { CAPTURE, REFUND }
    public enum Direction { CREDIT, DEBIT }
    public enum Status { CAPTUREE, REMBOURSEE }
}
