package ma.cartati.reconciliation.compensation.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.reconciliation.compensation.enums.CompensationEntryType;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "compensation_entries")
public class CompensationEntry {
    @Id
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "file_pk", nullable = false)
    private CompensationFile file;
    @Column(nullable = false)
    private int position;
    @Column(nullable = false, columnDefinition = "text")
    private String operationId;
    @Column(nullable = false, columnDefinition = "text")
    private String transactionId;
    @Column(nullable = false)
    private long amountCents;
    @Column(nullable = false, length = 3)
    private String currency;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private CompensationEntryType type;

    protected CompensationEntry() {}

    CompensationEntry(CompensationFile file, int position, Input input) {
        id = UUID.randomUUID();
        this.file = file;
        this.position = position;
        operationId = reference(input.operationId());
        transactionId = reference(input.transactionId());
        amountCents = Objects.requireNonNull(input.amount()).movePointRight(2).longValueExact();
        if (amountCents < 0 || input.currency() == null || input.currency().length() != 3) {
            throw new IllegalArgumentException("Invalid compensation amount or currency");
        }
        currency = input.currency();
        type = Objects.requireNonNull(input.type());
    }

    static String reference(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Compensation identifier is required");
        }
        return value;
    }

    public UUID getId() { return id; }
    public CompensationFile getFile() { return file; }
    public int getPosition() { return position; }
    public String getOperationId() { return operationId; }
    public String getTransactionId() { return transactionId; }
    public BigDecimal getAmount() { return BigDecimal.valueOf(amountCents, 2); }
    public String getCurrency() { return currency; }
    public CompensationEntryType getType() { return type; }

    public record Input(String operationId, String transactionId, BigDecimal amount, String currency,
                        CompensationEntryType type) {}
}
