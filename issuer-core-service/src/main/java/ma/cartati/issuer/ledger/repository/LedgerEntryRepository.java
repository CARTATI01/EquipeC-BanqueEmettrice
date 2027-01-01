package ma.cartati.issuer.ledger.repository;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import jakarta.persistence.Tuple;
import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.ledger.entity.LedgerEntry;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;
import org.springframework.stereotype.Repository;
import org.hibernate.Session;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

@Repository
public class LedgerEntryRepository {
    private final EntityManager entities;

    public LedgerEntryRepository(EntityManager entities) {
        this.entities = entities;
    }

    public void insert(LedgerEntry entry) {
        entities.persist(entry);
        entities.flush();
    }

    public Optional<LedgerEntry> findById(UUID id) {
        return Optional.ofNullable(entities.find(LedgerEntry.class, id));
    }

    public List<ReconciliationRow> reconciliationEntries(Instant from, Instant to) {
        return entities.createQuery("""
                SELECT e AS entry, CASE WHEN COALESCE(
                    (SELECT SUM(r.amount) FROM LedgerEntry r WHERE r.originalEntryId = c.id AND r.type = :refund), 0)
                    = c.amount THEN true ELSE false END AS fullyRefunded
                FROM LedgerEntry e JOIN LedgerEntry c ON c.id = COALESCE(e.originalEntryId, e.id)
                WHERE e.type IN (:capture, :refund) AND e.createdAt >= :from AND e.createdAt < :to
                ORDER BY e.createdAt, e.id
                """, Tuple.class)
                .setParameter("from", from).setParameter("to", to)
                .setParameter("capture", LedgerEntryType.CAPTURE).setParameter("refund", LedgerEntryType.REFUND)
                .getResultList().stream()
                .map(row -> new ReconciliationRow(row.get("entry", LedgerEntry.class),
                        row.get("fullyRefunded", Boolean.class))).toList();
    }

    public record ReconciliationRow(LedgerEntry entry, boolean fullyRefunded) {}

    public Page<LedgerEntry> findHistory(UUID sourceId, Pageable page) {
        long total = entities.createQuery("""
                SELECT COUNT(e) FROM LedgerEntry e WHERE e.fundingSourceId = :source
                """, Long.class).setParameter("source", sourceId).getSingleResult();
        if (page.getOffset() >= total) {
            return new PageImpl<>(java.util.List.of(), page, total);
        }
        var entries = entities.unwrap(Session.class).createNativeQuery("""
                SELECT * FROM ledger_entries WHERE funding_source_id = :source
                ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset
                """, LedgerEntry.class).setParameter("source", sourceId)
                .setParameter("limit", page.getPageSize()).setParameter("offset", page.getOffset())
                .getResultList();
        return new PageImpl<>(entries, page, total);
    }

    public boolean hasCapture(UUID sourceId, String transactionId) {
        return !entities.createQuery("""
                SELECT e.id FROM LedgerEntry e
                WHERE e.fundingSourceId = :source AND e.transactionId = :transaction AND e.type = :type
                """, UUID.class)
                .setParameter("source", sourceId)
                .setParameter("transaction", transactionId)
                .setParameter("type", LedgerEntryType.CAPTURE)
                .setMaxResults(1).getResultList().isEmpty();
    }

    public BigDecimal refundedAmount(UUID captureId) {
        var total = entities.createQuery("""
                SELECT SUM(e.amount) FROM LedgerEntry e
                WHERE e.originalEntryId = :capture AND e.type = :type
                """, BigDecimal.class)
                .setParameter("capture", captureId)
                .setParameter("type", LedgerEntryType.REFUND)
                .getSingleResult();
        return total == null ? BigDecimal.ZERO : total;
    }
}
