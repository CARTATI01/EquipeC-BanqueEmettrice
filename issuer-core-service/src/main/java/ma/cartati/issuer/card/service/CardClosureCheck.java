package ma.cartati.issuer.card.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import ma.cartati.issuer.account.service.ClosureCheckResult;
import ma.cartati.issuer.account.service.LinkedCardClosureCheck;
import ma.cartati.issuer.card.repository.CardRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class CardClosureCheck implements LinkedCardClosureCheck {
    private final CardRepository cards;
    private final Clock clock;

    CardClosureCheck(CardRepository cards, @Qualifier("bankAccountClock") Clock clock) {
        this.cards = cards;
        this.clock = clock;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ClosureCheckResult checkLinkedCards(UUID accountId) {
        var now = clock.instant();
        return cards.hasUsableOrReactivableCards(accountId, LocalDate.ofInstant(now, ZoneOffset.UTC), now)
                ? ClosureCheckResult.BLOCKED : ClosureCheckResult.CLEAR;
    }
}
