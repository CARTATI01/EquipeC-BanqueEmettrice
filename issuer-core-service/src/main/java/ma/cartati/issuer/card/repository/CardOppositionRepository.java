package ma.cartati.issuer.card.repository;

import jakarta.persistence.EntityManager;
import ma.cartati.issuer.card.entity.CardOpposition;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class CardOppositionRepository {
    private final EntityManager entities;

    public CardOppositionRepository(EntityManager entities) {
        this.entities = entities;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(CardOpposition opposition) {
        entities.persist(opposition);
    }
}
