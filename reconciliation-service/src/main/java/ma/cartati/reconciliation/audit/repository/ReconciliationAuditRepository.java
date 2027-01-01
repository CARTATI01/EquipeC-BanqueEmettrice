package ma.cartati.reconciliation.audit.repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent.Actor;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent.Reason;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent.Resource;
import ma.cartati.reconciliation.audit.enums.AuditAction;
import ma.cartati.reconciliation.audit.enums.AuditOutcome;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class ReconciliationAuditRepository {
    private static final RowMapper<ReconciliationAuditEvent> EVENT = (rs, row) ->
            new ReconciliationAuditEvent(rs.getObject("id", UUID.class),
                    Actor.valueOf(rs.getString("actor")), rs.getObject("actor_id", UUID.class),
                    AuditAction.valueOf(rs.getString("action")), Resource.valueOf(rs.getString("resource_type")),
                    rs.getObject("resource_id", UUID.class),
                    rs.getObject("occurred_at", OffsetDateTime.class).toInstant(),
                    AuditOutcome.valueOf(rs.getString("outcome")),
                    rs.getString("reason_code") == null ? null : Reason.valueOf(rs.getString("reason_code")));

    private final JdbcClient jdbc;

    ReconciliationAuditRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insertResolution(UUID discrepancy, UUID admin, Instant time, String comment,
                                 String keyHash, String requestHash) {
        jdbc.sql("""
                INSERT INTO discrepancy_resolutions
                (discrepancy_id, actor_id, resolved_at, justification, key_hash, request_hash)
                VALUES (?, ?, ?, ?, ?, ?)
                """).params(discrepancy, admin, time.atOffset(java.time.ZoneOffset.UTC), comment, keyHash, requestHash)
                .update();
    }

    public boolean isResolutionReplay(UUID discrepancy, UUID admin, String keyHash, String requestHash) {
        return jdbc.sql("""
                SELECT discrepancy_id FROM discrepancy_resolutions
                WHERE discrepancy_id = ? AND actor_id = ? AND key_hash = ? AND request_hash = ?
                """).params(discrepancy, admin, keyHash, requestHash).query(UUID.class).optional().isPresent();
    }

    public void insert(ReconciliationAuditEvent event) {
        jdbc.sql("""
                INSERT INTO reconciliation_audit_events
                 (id, actor, actor_id, action, resource_type, resource_id, occurred_at, outcome, reason_code)
                VALUES (:id, :actor, :actorId, :action, :resource, :resourceId, :occurred, :outcome, :reason)
                """)
                .param("id", event.id()).param("actor", event.actor().name()).param("actorId", event.actorId())
                .param("action", event.action().name()).param("resource", event.resource().name())
                .param("resourceId", event.resourceId()).param("occurred", event.occurredAt().atOffset(ZoneOffset.UTC))
                .param("outcome", event.outcome().name())
                .param("reason", event.reason() == null ? null : event.reason().name()).update();
    }

    public List<ReconciliationAuditEvent> find(Filter filter, long offset, int limit) {
        return jdbc.sql("""
                SELECT id, actor, actor_id, action, resource_type, resource_id, occurred_at, outcome, reason_code
                FROM reconciliation_audit_events
                WHERE occurred_at >= COALESCE(CAST(:from AS TIMESTAMP WITH TIME ZONE), occurred_at)
                  AND (CAST(:to AS TIMESTAMP WITH TIME ZONE) IS NULL OR occurred_at < :to)
                  AND actor = COALESCE(:actor, actor)
                  AND (CAST(:actorId AS UUID) IS NULL OR actor_id = :actorId)
                  AND action = COALESCE(:action, action)
                  AND resource_type = COALESCE(:resource, resource_type)
                  AND (CAST(:resourceId AS UUID) IS NULL OR resource_id = :resourceId)
                  AND outcome = COALESCE(:outcome, outcome)
                ORDER BY occurred_at DESC, id DESC LIMIT :limit OFFSET :offset
                """)
                .param("from", filter.from() == null ? null : filter.from().atOffset(ZoneOffset.UTC))
                .param("to", filter.to() == null ? null : filter.to().atOffset(ZoneOffset.UTC))
                .param("actor", name(filter.actor())).param("actorId", filter.actorId())
                .param("action", name(filter.action())).param("resource", name(filter.resource()))
                .param("resourceId", filter.resourceId()).param("outcome", name(filter.outcome()))
                .param("limit", limit).param("offset", offset)
                .query(EVENT)
                .list();
    }

    public Optional<ReconciliationAuditEvent> findById(UUID id) {
        return jdbc.sql("""
                SELECT id, actor, actor_id, action, resource_type, resource_id, occurred_at, outcome, reason_code
                FROM reconciliation_audit_events WHERE id = :id
                """).param("id", id).query(EVENT).optional();
    }

    private static String name(Enum<?> value) {
        return value == null ? null : value.name();
    }

    public record Filter(Instant from, Instant to, Actor actor, UUID actorId, AuditAction action,
            Resource resource, UUID resourceId, AuditOutcome outcome) {}
}
