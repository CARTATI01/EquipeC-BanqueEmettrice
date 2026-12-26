package ma.cartati.issuer.deposit.repository;

import jakarta.persistence.EntityManager;
import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.deposit.entity.Deposit;
import org.springframework.stereotype.Repository;

@Repository
public class DepositRepository {
    private final EntityManager entities;

    public DepositRepository(EntityManager entities) {
        this.entities = entities;
    }

    public Optional<Deposit> findByAccountAndOperation(UUID accountId, String operationId) {
        return entities.createQuery("""
                SELECT d FROM Deposit d WHERE d.bankAccountId = :account AND d.operationId = :operation
                """, Deposit.class).setParameter("account", accountId)
                .setParameter("operation", operationId).getResultList().stream().findFirst();
    }

    public void insert(Deposit deposit) {
        entities.persist(deposit);
    }
}
