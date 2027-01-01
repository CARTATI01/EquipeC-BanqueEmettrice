package ma.cartati.reconciliation.audit.entity;

import java.time.Instant;
import java.util.UUID;
import ma.cartati.reconciliation.audit.enums.AuditAction;
import ma.cartati.reconciliation.audit.enums.AuditOutcome;

public record ReconciliationAuditEvent(UUID id, Actor actor, UUID actorId, AuditAction action,
        Resource resource, UUID resourceId, Instant occurredAt, AuditOutcome outcome, Reason reason) {
    public enum Actor { ADMIN, SWITCH, SYSTEM }
    public enum Resource { COMPENSATION_FILE, BATCH }
    public enum Reason {
        INVALID_INTEGRITY, COMPENSATION_FILE_NOT_FOUND, COMPENSATION_FILE_NOT_VALIDATED,
        ACTIVE_BATCH_EXISTS, IDEMPOTENCY_CONFLICT, ENGINE_UNAVAILABLE, ENGINE_FAILURE
    }
}
