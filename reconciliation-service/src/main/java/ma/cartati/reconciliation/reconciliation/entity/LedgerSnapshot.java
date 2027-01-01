package ma.cartati.reconciliation.reconciliation.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import ma.cartati.reconciliation.compensation.enums.CompensationEntryType;

/** Copie locale de l'écriture C au moment du rapprochement. */
@Embeddable
public class LedgerSnapshot {
    public enum Direction { DEBIT, CREDIT }
    public enum TransactionStatus { CAPTUREE, REMBOURSEE }

    @Column(columnDefinition = "text")
    private String fundingSourceId;
    @Column(columnDefinition = "text")
    private String operationId;
    @Column(columnDefinition = "text")
    private String transactionId;
    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private CompensationEntryType entryType;
    @Enumerated(EnumType.STRING)
    @Column(length = 8)
    private Direction direction;
    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private TransactionStatus transactionStatus;
    private Long amountCents;
    @Column(length = 3)
    private String currency;
    private Instant ledgerCreatedAt;

    protected LedgerSnapshot() {}

    public LedgerSnapshot(String fundingSourceId, String operationId, String transactionId,
                          CompensationEntryType type, Direction direction, TransactionStatus status,
                          BigDecimal amount, String currency, Instant createdAt) {
        this.fundingSourceId = reference(fundingSourceId);
        this.operationId = reference(operationId);
        this.transactionId = reference(transactionId);
        this.entryType = Objects.requireNonNull(type);
        this.direction = Objects.requireNonNull(direction);
        this.transactionStatus = Objects.requireNonNull(status);
        this.amountCents = amount.movePointRight(2).longValueExact();
        if (amountCents < 0 || currency == null || currency.isBlank() || currency.length() != 3) {
            throw new IllegalArgumentException("Invalid ledger amount or currency");
        }
        if ((type == CompensationEntryType.CAPTURE) != (direction == Direction.DEBIT)) {
            throw new IllegalArgumentException("Invalid ledger direction");
        }
        this.currency = currency;
        this.ledgerCreatedAt = Objects.requireNonNull(createdAt);
    }

    private static String reference(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing ledger reference");
        return value;
    }

    public String getFundingSourceId() { return fundingSourceId; }
    public String getOperationId() { return operationId; }
    public String getTransactionId() { return transactionId; }
    public CompensationEntryType getType() { return entryType; }
    public Direction getDirection() { return direction; }
    public TransactionStatus getTransactionStatus() { return transactionStatus; }
    public BigDecimal getAmount() { return BigDecimal.valueOf(amountCents, 2); }
    public String getCurrency() { return currency; }
    public Instant getCreatedAt() { return ledgerCreatedAt; }
}
