package ma.cartati.issuer.card.repository;

import jakarta.persistence.EntityManager;
import ma.cartati.issuer.card.entity.Card;
import ma.cartati.issuer.card.entity.CardPanFingerprint;
import ma.cartati.issuer.card.entity.CardPanProtection;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class CardPanRepository {

    private final EntityManager entityManager;

    public CardPanRepository(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    public void insertProtection(CardPanProtection protection) {
        entityManager.persist(protection);
    }

    public void insertCard(Card card) {
        entityManager.persist(card);
    }

    public void flush() {
        entityManager.flush();
    }

    public void insertFingerprint(CardPanFingerprint fingerprint) {
        entityManager.persist(fingerprint);
    }
}
