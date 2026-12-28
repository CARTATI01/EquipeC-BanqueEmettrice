package ma.cartati.issuer.audit.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import ma.cartati.issuer.audit.entity.AuditEvent;
import org.springframework.stereotype.Repository;

@Repository
public class AuditEventRepository {

    private static final int MAX_PAGE_SIZE = 100;
    private final EntityManager entities;

    public AuditEventRepository(EntityManager entities) {
        this.entities = entities;
    }

    public void insert(AuditEvent event) {
        entities.persist(event);
        entities.flush();
    }

    public List<AuditEventView> find(AuditEventFilter filter, int offset, int limit) {
        validatePage(offset, limit);
        return search(filter, offset, limit, null);
    }

    public List<AuditEventView> findWithLookahead(AuditEventFilter filter, int offset, int limit) {
        validatePage(offset, limit);
        return search(filter, offset, limit + 1, null);
    }

    public java.util.Optional<AuditEventView> findById(java.util.UUID id) {
        return search(new AuditEventFilter(null, null, null, null, null, null, null, null, null),
                0, 1, java.util.Objects.requireNonNull(id)).stream().findFirst();
    }

    private static void validatePage(int offset, int limit) {
        if (offset < 0 || limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Audit page requires a non-negative offset and a limit from 1 to 100");
        }
    }

    private List<AuditEventView> search(AuditEventFilter filter, int offset, int limit, java.util.UUID id) {
        var criteria = entities.getCriteriaBuilder();
        var query = criteria.createQuery(AuditEventView.class);
        var event = query.from(AuditEvent.class);
        var matches = new ArrayList<Predicate>();
        match(criteria, event, matches, "id", id);
        match(criteria, event, matches, "actorId", filter.actorId());
        match(criteria, event, matches, "actorRole", filter.actorRole());
        match(criteria, event, matches, "action", filter.action());
        match(criteria, event, matches, "resourceType", filter.resourceType());
        match(criteria, event, matches, "resourceId", filter.resourceId());
        match(criteria, event, matches, "outcome", filter.outcome());
        match(criteria, event, matches, "transactionId", filter.transactionId());
        var occurredAt = event.<Instant>get("occurredAt");
        if (filter.from() != null) {
            matches.add(criteria.greaterThanOrEqualTo(occurredAt, filter.from()));
        }
        if (filter.to() != null) {
            matches.add(criteria.lessThan(occurredAt, filter.to()));
        }
        query.select(criteria.construct(AuditEventView.class, event.get("id"), event.get("actorId"),
                        event.get("actorRole"), event.get("action"), event.get("resourceType"),
                        event.get("resourceId"), event.get("transactionId"), event.get("reasonCode"),
                        occurredAt, event.get("outcome"), event.get("businessReasonCode")))
                .where(matches.toArray(Predicate[]::new))
                .orderBy(criteria.desc(occurredAt), criteria.desc(event.get("id")));
        return entities.createQuery(query).setFirstResult(offset).setMaxResults(limit).getResultList();
    }

    private static void match(CriteriaBuilder builder, Root<AuditEvent> event, List<Predicate> matches,
                              String field, Object value) {
        if (value != null) {
            matches.add(builder.equal(event.get(field), value));
        }
    }
}
