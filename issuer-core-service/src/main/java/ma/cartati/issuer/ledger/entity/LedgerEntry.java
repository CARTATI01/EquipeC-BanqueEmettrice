package ma.cartati.issuer.ledger.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.issuer.ledger.enums.LedgerDirection;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "ledger_entries")
public class LedgerEntry {
    private static final BigDecimal MAX_AMOUNT = BigDecimal.valueOf(Long.MAX_VALUE, 2);

    @Id
    private UUID id;
    @Column(name = "funding_source_id", nullable = false, updatable = false)
    private UUID fundingSourceId;
    @Column(name = "operation_id", nullable = false, updatable = false, columnDefinition = "text")
    private String operationId;
    @Column(name = "transaction_id", updatable = false, columnDefinition = "text")
    private String transactionId;
    @Column(nullable = false, updatable = false, columnDefinition = "numeric")
    private BigDecimal amount;
    @Column(nullable = false, updatable = false, length = 3)
    private String currency;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 6)
    private LedgerDirection direction;
    @Enumerated(EnumType.STRING)
    @Column(name = "entry_type", nullable = false, updatable = false, length = 8)
    private LedgerEntryType type;
    @Column(name = "original_entry_id", updatable = false)
    private UUID originalEntryId;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected LedgerEntry() {
    }

    public LedgerEntry(UUID fundingSourceId, String operationId, String transactionId, BigDecimal amount,
                       String currency, LedgerDirection direction, LedgerEntryType type, UUID originalEntryId,
                       Instant createdAt) {
        this.id = UUID.randomUUID();
        this.fundingSourceId = Objects.requireNonNull(fundingSourceId, "fundingSourceId");
        this.operationId = reference(operationId);
        this.type = Objects.requireNonNull(type, "type");
        this.direction = Objects.requireNonNull(direction, "direction");
        var expectedDirection = type == LedgerEntryType.CAPTURE ? LedgerDirection.DEBIT : LedgerDirection.CREDIT;
        if (direction != expectedDirection) {
            throw new IllegalArgumentException("Invalid ledger direction");
        }
        boolean monetic = type == LedgerEntryType.CAPTURE || type == LedgerEntryType.REFUND;
        if (monetic != (transactionId != null) || (type == LedgerEntryType.REFUND) != (originalEntryId != null)) {
            throw new IllegalArgumentException("Invalid ledger references");
        }
        this.transactionId = monetic ? reference(transactionId) : null;
        this.originalEntryId = originalEntryId;
        if (!"MAD".equals(currency)) {
            throw new IllegalArgumentException("Ledger currency must be MAD");
        }
        this.currency = currency;
        this.amount = exactAmount(amount);
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    private static String reference(String value) {
        if (value == null || value.isBlank() || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid ledger identifier");
        }
        return value;
    }

    private static BigDecimal exactAmount(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0 || amount.compareTo(MAX_AMOUNT) > 0) {
            throw new IllegalArgumentException("Amount must be positive and fit in int64 cents");
        }
        try {
            return amount.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException failure) {
            throw new IllegalArgumentException("Amount must be representable in whole cents", failure);
        }
    }

    public UUID getId() { return id; }
    public UUID getFundingSourceId() { return fundingSourceId; }
    public String getOperationId() { return operationId; }
    public String getTransactionId() { return transactionId; }
    public BigDecimal getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public LedgerDirection getDirection() { return direction; }
    public LedgerEntryType getType() { return type; }
    public UUID getOriginalEntryId() { return originalEntryId; }
    public Instant getCreatedAt() { return createdAt; }
}
