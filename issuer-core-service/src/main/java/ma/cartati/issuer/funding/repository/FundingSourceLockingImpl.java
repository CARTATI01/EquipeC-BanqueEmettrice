package ma.cartati.issuer.funding.repository;

import jakarta.persistence.CacheRetrieveMode;
import jakarta.persistence.EntityManager;
import java.sql.Connection;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.funding.entity.FundingSource;
import org.hibernate.FlushMode;
import org.hibernate.engine.spi.SessionImplementor;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class FundingSourceLockingImpl implements FundingSourceLocking {

    private final EntityManager entityManager;

    FundingSourceLockingImpl(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @Override
    public Optional<FundingSource> findByIdForUpdate(UUID id) {
        Objects.requireNonNull(id, "id");
        if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("Funding source locking requires a write transaction");
        }

        var session = entityManager.unwrap(SessionImplementor.class);
        var descriptor = session.getFactory().getMappingMetamodel().getEntityDescriptor(FundingSource.class);
        var key = session.generateEntityKey(id, descriptor);
        var context = session.getPersistenceContextInternal();
        if (context.getEntity(key) != null || context.getProxy(key) != null) {
            throw new IllegalStateException("Funding source must be locked before loading it");
        }

        int isolation = session.doReturningWork(Connection::getTransactionIsolation);
        if (isolation != Connection.TRANSACTION_READ_COMMITTED) {
            throw new IllegalStateException("Funding source locking requires READ COMMITTED isolation");
        }

        // A scalar query locks only the root row and must not flush pending changes before locking.
        boolean found = !session.createNativeQuery(
                        "SELECT id FROM funding_sources WHERE id = :id FOR UPDATE", UUID.class)
                .setParameter("id", id)
                .setHibernateFlushMode(FlushMode.MANUAL)
                .getResultList().isEmpty();
        if (!found) {
            return Optional.empty();
        }
        return Optional.of(entityManager.find(FundingSource.class, id,
                Map.of("jakarta.persistence.cache.retrieveMode", CacheRetrieveMode.BYPASS)));
    }
}
