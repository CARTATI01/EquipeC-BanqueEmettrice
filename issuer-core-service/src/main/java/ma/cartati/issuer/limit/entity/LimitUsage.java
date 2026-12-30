package ma.cartati.issuer.limit.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.time.temporal.ChronoUnit;
import ma.cartati.issuer.card.entity.Card;
import ma.cartati.issuer.limit.enums.LimitPeriod;

@Entity
@Table(name = "limit_usages")
public class LimitUsage {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @Column(name = "card_id", nullable = false, updatable = false)
    private UUID cardId;
    @Enumerated(EnumType.STRING)
    @Column(name = "period_type", nullable = false, updatable = false, length = 32)
    private LimitPeriod periodType;
    @Column(name = "period_start", nullable = false, updatable = false)
    private Instant periodStart;
    @Column(name = "period_end", nullable = false, updatable = false)
    private Instant periodEnd;
    @Column(name = "reserved_amount", nullable = false, columnDefinition = "numeric")
    private BigDecimal reservedAmount;
    @Column(name = "captured_amount", nullable = false, columnDefinition = "numeric")
    private BigDecimal capturedAmount;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Version
    @Column(nullable = false)
    private Long version;

    protected LimitUsage() {}

    /** The caller supplies business boundaries and holds the funding source lock. */
    public LimitUsage(Card card, LimitPeriod periodType, Instant start, Instant end, Instant now) {
        cardId = Objects.requireNonNull(card.getId());
        this.periodType = Objects.requireNonNull(periodType);
        periodStart = start.truncatedTo(ChronoUnit.MICROS);
        periodEnd = end.truncatedTo(ChronoUnit.MICROS);
        if (!periodEnd.isAfter(periodStart)) {
            throw new IllegalArgumentException("Invalid limit window");
        }
        reservedAmount = BigDecimal.ZERO.setScale(2);
        capturedAmount = reservedAmount;
        updatedAt = Objects.requireNonNull(now);
    }

    public BigDecimal getUsed() { return reservedAmount.add(capturedAmount); }

    public void reserve(Card card, BigDecimal amount, Instant now) {
        BigDecimal value = positive(amount);
        if (!cardId.equals(card.getId()) || now.isBefore(periodStart) || !now.isBefore(periodEnd)) {
            throw new IllegalArgumentException("Wrong card or limit window");
        }
        var policy = card.getPolicy();
        var limit = periodType == LimitPeriod.DAILY ? policy.getDailyLimit() : policy.getMonthlyLimit();
        if (getUsed().add(value).compareTo(limit) > 0) {
            throw new IllegalStateException("Card limit exceeded");
        }
        reservedAmount = reservedAmount.add(value);
        updatedAt = now;
    }

    public void release(BigDecimal amount, Instant now) {
        BigDecimal value = positive(amount);
        if (reservedAmount.compareTo(value) < 0) {
            throw new IllegalStateException("Insufficient reserved usage");
        }
        updatedAt = Objects.requireNonNull(now);
        reservedAmount = reservedAmount.subtract(value);
    }

    public void capture(BigDecimal amount, Instant now) {
        BigDecimal value = positive(amount);
        release(value, now);
        capturedAmount = capturedAmount.add(value);
    }

    private static BigDecimal positive(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("Expected positive usage");
        }
        try {
            return amount.setScale(2, java.math.RoundingMode.UNNECESSARY);
        } catch (ArithmeticException failure) {
            throw new IllegalArgumentException("Expected whole cents", failure);
        }
    }

    public UUID getId() { return id; }
    public UUID getCardId() { return cardId; }
    public LimitPeriod getPeriodType() { return periodType; }
    public Instant getPeriodStart() { return periodStart; }
    public Instant getPeriodEnd() { return periodEnd; }
    public BigDecimal getReservedAmount() { return reservedAmount; }
    public BigDecimal getCapturedAmount() { return capturedAmount; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Long getVersion() { return version; }
}
