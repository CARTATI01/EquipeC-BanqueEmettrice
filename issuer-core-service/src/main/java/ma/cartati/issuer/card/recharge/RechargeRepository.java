package ma.cartati.issuer.card.recharge;

import jakarta.persistence.EntityManager;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class RechargeRepository {
    private final EntityManager entities;

    RechargeRepository(EntityManager entities) {
        this.entities = entities;
    }

    Optional<Recharge> findBySourceAndOperation(UUID source, String operation) {
        return entities.createQuery("""
                SELECT r FROM Recharge r WHERE r.prepaidBalanceId = :source AND r.operationId = :operation
                """, Recharge.class).setParameter("source", source).setParameter("operation", operation)
                .getResultList().stream().findFirst();
    }

    void insert(Recharge recharge) {
        entities.persist(recharge);
    }
}
