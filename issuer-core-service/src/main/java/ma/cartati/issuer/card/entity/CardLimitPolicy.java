package ma.cartati.issuer.card.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.issuer.card.enums.CardType;
import ma.cartati.issuer.card.enums.IdentificationLevel;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "card_limit_policies")
public class CardLimitPolicy {
    private static final Currency MAD = Currency.getInstance("MAD");
    @Id
    private UUID id;
    @Enumerated(EnumType.STRING)
    @Column(name = "card_type", nullable = false, length = 7)
    private CardType type;
    @Enumerated(EnumType.STRING)
    @Column(name = "identification_level", length = 9)
    private IdentificationLevel identificationLevel;
    @Column(name = "policy_scope", nullable = false, length = 18)
    private String scope;
    @Column(name = "revision", nullable = false)
    private int revision;
    @Column(name = "daily_cents", nullable = false)
    @Convert(converter = MadCentsConverter.class)
    private BigDecimal dailyLimit;
    @Column(name = "monthly_cents", nullable = false)
    @Convert(converter = MadCentsConverter.class)
    private BigDecimal monthlyLimit;
    @Column(name = "provision_max_cents")
    @Convert(converter = MadCentsConverter.class)
    private BigDecimal provisionMax;
    @Column(name = "virtual_budget_max_cents")
    @Convert(converter = MadCentsConverter.class)
    private BigDecimal virtualBudgetMax;

    protected CardLimitPolicy() {
    }

    public CardLimitPolicy(UUID id, CardType type, IdentificationLevel level, int revision,
                           BigDecimal dailyLimit, BigDecimal monthlyLimit, BigDecimal provisionMax,
                           BigDecimal virtualBudgetMax) {
        this.id = Objects.requireNonNull(id, "policy id");
        this.type = Objects.requireNonNull(type, "card type");
        this.dailyLimit = exact(Objects.requireNonNull(dailyLimit, "daily limit"));
        this.monthlyLimit = exact(Objects.requireNonNull(monthlyLimit, "monthly limit"));
        this.provisionMax = exact(provisionMax);
        this.virtualBudgetMax = exact(virtualBudgetMax);
        if ((type == CardType.PREPAID) != (level != null)
                || (type == CardType.PREPAID) != (provisionMax != null)
                || (type == CardType.VIRTUAL) != (virtualBudgetMax != null)
                || revision < 1 || dailyLimit.signum() < 0 || monthlyLimit.compareTo(dailyLimit) < 0
                || (provisionMax != null && provisionMax.signum() <= 0)
                || (virtualBudgetMax != null && virtualBudgetMax.signum() <= 0)) {
            throw new IllegalArgumentException("Invalid card limit policy");
        }
        this.identificationLevel = level;
        this.scope = level == null ? type.name() : type.name() + "_" + level.name();
        this.revision = revision;
    }

    private static BigDecimal exact(BigDecimal amount) {
        if (amount == null) {
            return null;
        }
        try {
            amount.movePointRight(2).longValueExact();
            return amount.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException failure) {
            throw new IllegalArgumentException("Card policy amount must be exact in int64 cents", failure);
        }
    }

    public UUID getId() { return id; }
    public String getScope() { return scope; }
    public CardType getType() { return type; }
    public IdentificationLevel getIdentificationLevel() { return identificationLevel; }
    public int getRevision() { return revision; }
    public Currency getCurrency() { return MAD; }
    public BigDecimal getDailyLimit() { return dailyLimit; }
    public BigDecimal getMonthlyLimit() { return monthlyLimit; }
    public BigDecimal getProvisionMax() { return provisionMax; }
    public BigDecimal getVirtualBudgetMax() { return virtualBudgetMax; }
}
