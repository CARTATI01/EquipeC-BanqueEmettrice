package ma.cartati.issuer.card.entity;

import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Entity;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import ma.cartati.issuer.account.entity.BankAccount;
import ma.cartati.issuer.card.enums.CardType;

@Entity
@DiscriminatorValue("CLASSIC")
public class ClassicCard extends Card {
    protected ClassicCard() {
    }

    public ClassicCard(BankAccount account, String last4, Instant issuedAt, LocalDate expirationDate, CardLimitPolicy policy) {
        super(account.getHolderId(), last4, issuedAt, expirationDate, policy, CardType.CLASSIC, null);
        linkAccount(account);
    }

    @Override
    public CardType getType() { return CardType.CLASSIC; }
    @Override
    public UUID getFundingSourceId() { return linkedAccountId(); }
}
