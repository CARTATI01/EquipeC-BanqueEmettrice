package ma.cartati.issuer.card.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.issuer.card.enums.CardType;
import ma.cartati.issuer.card.enums.IdentificationLevel;

@Entity
@DiscriminatorValue("PREPAID")
public class PrepaidCard extends Card {
    @Column(name = "prepaid_balance_id", updatable = false)
    private UUID prepaidBalanceId;
    @Enumerated(EnumType.STRING)
    @Column(name = "identification_level", updatable = false, length = 9)
    private IdentificationLevel identificationLevel;

    protected PrepaidCard() {
    }

    public PrepaidCard(PrepaidBalance balance, IdentificationLevel level, String last4, Instant issuedAt,
                       LocalDate expirationDate, CardLimitPolicy policy) {
        super(balance.getHolderId(), last4, issuedAt, expirationDate, policy, CardType.PREPAID, level);
        if (!balance.isActive()) {
            throw new IllegalArgumentException("Card requires an active provision");
        }
        this.prepaidBalanceId = Objects.requireNonNull(balance.getId(), "persisted provision");
        this.identificationLevel = Objects.requireNonNull(level, "identification level");
    }

    public IdentificationLevel getIdentificationLevel() { return identificationLevel; }
    @Override
    public CardType getType() { return CardType.PREPAID; }
    @Override
    public UUID getFundingSourceId() { return prepaidBalanceId; }
}
