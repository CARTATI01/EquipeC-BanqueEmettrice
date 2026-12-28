package ma.cartati.issuer.card.recharge;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "prepaid_recharges")
public class Recharge {
    @Id
    private UUID id;
    @Column(nullable = false, updatable = false)
    private UUID prepaidBalanceId;
    @Column(nullable = false, updatable = false, columnDefinition = "text")
    private String operationId;
    @Column(nullable = false, updatable = false, columnDefinition = "numeric")
    private BigDecimal amount;
    @Column(nullable = false, updatable = false, length = 3)
    private String currency;
    @Column(nullable = false, updatable = false)
    private UUID performedBy;
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    protected Recharge() {}

    Recharge(UUID source, String operationId, long cents, String currency, UUID actor, Instant createdAt) {
        if (operationId == null || operationId.isBlank() || operationId.codePoints().anyMatch(Character::isISOControl)
                || cents <= 0 || !"MAD".equals(currency)) {
            throw new IllegalArgumentException("Invalid prepaid recharge");
        }
        id = UUID.randomUUID();
        prepaidBalanceId = source;
        this.operationId = operationId;
        amount = BigDecimal.valueOf(cents, 2);
        this.currency = currency;
        performedBy = actor;
        this.createdAt = createdAt;
    }

    boolean matches(Recharge proposed) {
        return performedBy.equals(proposed.performedBy) && amount.compareTo(proposed.amount) == 0
                && currency.equals(proposed.currency);
    }

    BigDecimal amount() { return amount; }
    Instant createdAt() { return createdAt; }
}
