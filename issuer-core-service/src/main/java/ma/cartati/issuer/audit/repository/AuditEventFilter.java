package ma.cartati.issuer.audit.repository;

import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.audit.enums.AuditActorRole;
import ma.cartati.issuer.audit.enums.AuditOutcome;
import ma.cartati.issuer.audit.enums.AuditResourceType;

/** Inclusive lower bound and exclusive upper bound on occurredAt. */
public record AuditEventFilter(UUID actorId, AuditActorRole actorRole, AuditAction action,
                               AuditResourceType resourceType, UUID resourceId, AuditOutcome outcome,
                               String transactionId, Instant from, Instant to) {
    public AuditEventFilter {
        if (from != null && to != null && !from.isBefore(to)) {
            throw new IllegalArgumentException("Invalid audit time range");
        }
    }
}
