package ma.cartati.issuer.deposit.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "deposits")
public class Deposit {
    private static final BigDecimal MAX_AMOUNT = BigDecimal.valueOf(Long.MAX_VALUE, 2);

    @Id
    private UUID id;
    @Column(name = "bank_account_id", nullable = false, updatable = false)
    private UUID bankAccountId;
    @Column(name = "operation_id", nullable = false, updatable = false, columnDefinition = "text")
    private String operationId;
    @Column(nullable = false, updatable = false, columnDefinition = "numeric")
    private BigDecimal amount;
    @Column(nullable = false, updatable = false, length = 3)
    private String currency;
    @Column(name = "performed_by", nullable = false, updatable = false)
    private UUID performedBy;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Deposit() {
    }

    public Deposit(UUID bankAccountId, String operationId, BigDecimal amount, String currency, UUID performedBy,
                   Instant createdAt) {
        this.id = UUID.randomUUID();
        this.bankAccountId = Objects.requireNonNull(bankAccountId, "bankAccountId");
        this.performedBy = Objects.requireNonNull(performedBy, "performedBy");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        if (operationId == null || operationId.isBlank() || operationId.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid deposit operation identifier");
        }
        if (!"MAD".equals(currency)) {
            throw new IllegalArgumentException("Deposit currency must be MAD");
        }
        if (amount == null || amount.signum() <= 0 || amount.compareTo(MAX_AMOUNT) > 0) {
            throw new IllegalArgumentException("Deposit amount must be positive and fit in int64 cents");
        }
        try {
            this.amount = amount.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException failure) {
            throw new IllegalArgumentException("Deposit amount must be exact in cents", failure);
        }
        this.operationId = operationId;
        this.currency = currency;
    }

    public UUID getBankAccountId() { return bankAccountId; }
    public String getOperationId() { return operationId; }
    public BigDecimal getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public UUID getPerformedBy() { return performedBy; }
    public Instant getCreatedAt() { return createdAt; }
}
