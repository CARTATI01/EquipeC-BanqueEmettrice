package ma.cartati.issuer.card.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.issuer.account.entity.BankAccount;
import ma.cartati.issuer.card.enums.CardType;

@Entity
@DiscriminatorValue("VIRTUAL")
public class VirtualCard extends Card {
    public static final Duration MAX_VALIDITY = Duration.ofHours(24);
    @Column(updatable = false)
    private Instant expiresAt;
    @Column(updatable = false)
    private Long maxAmountCents;
    @Column(updatable = false)
    private Boolean singleUse;
    @Column(updatable = false, columnDefinition = "text")
    private String allowedMerchantId;

    protected VirtualCard() {
    }

    public VirtualCard(BankAccount account, UUID holderId, String last4, Instant issuedAt, LocalDate expirationDate,
                       CardLimitPolicy policy, Instant expiresAt, BigDecimal maxAmount, boolean singleUse,
                       String allowedMerchantId) {
        super(holderId, last4, issuedAt, expirationDate, policy, CardType.VIRTUAL, null);
        linkAccount(account);
        this.expiresAt = Objects.requireNonNull(expiresAt, "virtual expiration");
        long cents;
        try {
            cents = Objects.requireNonNull(maxAmount, "maximum amount").movePointRight(2).longValueExact();
        } catch (ArithmeticException failure) {
            throw new IllegalArgumentException("Virtual budget must be exact in int64 cents", failure);
        }
        if (!expiresAt.isAfter(issuedAt) || expiresAt.isAfter(issuedAt.plus(MAX_VALIDITY))
                || cents <= 0 || maxAmount.compareTo(policy.getVirtualBudgetMax()) > 0
                || (allowedMerchantId != null && allowedMerchantId.isBlank())) {
            throw new IllegalArgumentException("Invalid virtual card restrictions");
        }
        this.maxAmountCents = cents;
        this.singleUse = singleUse;
        this.allowedMerchantId = allowedMerchantId;
    }

    public Instant getExpiresAt() { return expiresAt; }
    public BigDecimal getMaxAmount() { return BigDecimal.valueOf(maxAmountCents, 2); }
    public boolean isSingleUse() { return singleUse; }
    public String getAllowedMerchantId() { return allowedMerchantId; }
    public boolean permitsMerchant(String merchantId) {
        return allowedMerchantId == null || allowedMerchantId.equals(merchantId);
    }
    @Override
    public boolean isExpiredAt(Instant instant) {
        return super.isExpiredAt(instant) || !instant.isBefore(expiresAt);
    }
    @Override
    public CardType getType() { return CardType.VIRTUAL; }
    @Override
    public UUID getFundingSourceId() { return linkedAccountId(); }
}
