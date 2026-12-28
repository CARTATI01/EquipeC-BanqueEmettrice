package ma.cartati.issuer.card.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.issuer.account.entity.BankAccount;
import ma.cartati.issuer.card.enums.CardStatus;
import ma.cartati.issuer.card.enums.CardType;
import ma.cartati.issuer.card.enums.IdentificationLevel;

@Entity
@Table(name = "cards")
@Inheritance(strategy = InheritanceType.SINGLE_TABLE)
@DiscriminatorColumn(name = "card_type", length = 7)
public abstract class Card {
    @Id
    private UUID id;
    @Column(nullable = false, updatable = false)
    private UUID cardReference;
    @Column(nullable = false, updatable = false)
    private UUID holderId;
    @Column(nullable = false, updatable = false, length = 4)
    private String last4;
    @Column(nullable = false, updatable = false)
    private Instant issuedAt;
    @Column(nullable = false, updatable = false)
    private LocalDate expirationDate;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 7)
    private CardStatus status = CardStatus.ACTIVE;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "policy_id", nullable = false, updatable = false)
    private CardLimitPolicy policy;
    @Column(name = "policy_scope", nullable = false, updatable = false, length = 18)
    private String policyScope;
    @Column(name = "account_id", updatable = false)
    private UUID accountId;
    @Version
    @Column(nullable = false)
    private Long version;

    protected Card() {
    }

    protected Card(UUID holderId, String last4, Instant issuedAt, LocalDate expirationDate, CardLimitPolicy policy,
                   CardType type, IdentificationLevel level) {
        this.id = UUID.randomUUID();
        this.cardReference = UUID.randomUUID();
        this.holderId = Objects.requireNonNull(holderId, "holder id");
        if (last4 == null || !last4.matches("[0-9]{4}")) {
            throw new IllegalArgumentException("Invalid card display suffix");
        }
        this.last4 = last4;
        this.issuedAt = Objects.requireNonNull(issuedAt, "issue time");
        this.expirationDate = Objects.requireNonNull(expirationDate, "expiration date");
        this.policy = Objects.requireNonNull(policy, "policy");
        if (policy.getType() != type || policy.getIdentificationLevel() != level) {
            throw new IllegalArgumentException("Limit policy does not match card product");
        }
        this.policyScope = policy.getScope();
    }

    protected void linkAccount(BankAccount account) {
        if (!account.isActive() || !holderId.equals(account.getHolderId())) {
            throw new IllegalArgumentException("Card requires the holder's active account");
        }
        this.accountId = Objects.requireNonNull(account.getId(), "persisted account");
    }

    protected UUID linkedAccountId() { return accountId; }

    public abstract CardType getType();
    public abstract UUID getFundingSourceId();
    public UUID getId() { return id; }
    public UUID getCardReference() { return cardReference; }
    public UUID getHolderId() { return holderId; }
    public Instant getIssuedAt() { return issuedAt; }
    public LocalDate getExpirationDate() { return expirationDate; }
    public CardStatus getStatus() { return status; }
    public CardLimitPolicy getPolicy() { return policy; }
    public String getMaskedPan() { return "************" + last4; }

    public boolean isExpiredAt(Instant instant) {
        return getStatus() == CardStatus.EXPIRED
                || LocalDate.ofInstant(instant, ZoneOffset.UTC).isAfter(expirationDate);
    }

    public void oppose(Instant instant) {
        if (status != CardStatus.ACTIVE || isExpiredAt(instant)) {
            throw new IllegalStateException("Card is not eligible for opposition");
        }
        status = CardStatus.BLOCKED;
    }

    public void close() {
        if (status != CardStatus.ACTIVE && status != CardStatus.BLOCKED && status != CardStatus.EXPIRED) {
            throw new IllegalStateException("Card is not eligible for closure");
        }
        status = CardStatus.CLOSED;
    }
}
