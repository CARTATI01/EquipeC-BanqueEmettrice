package ma.cartati.issuer.audit.repository;

import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.audit.enums.AuditActorRole;
import ma.cartati.issuer.audit.enums.AuditBusinessReason;
import ma.cartati.issuer.audit.enums.AuditOutcome;
import ma.cartati.issuer.audit.enums.AuditReasonCode;
import ma.cartati.issuer.audit.enums.AuditResourceType;

public record AuditEventView(UUID id, UUID actorId, AuditActorRole actorRole, AuditAction action,
                             AuditResourceType resourceType, UUID resourceId, String transactionId,
                             AuditReasonCode reasonCode, Instant occurredAt, AuditOutcome outcome,
                             AuditBusinessReason businessReasonCode) {
}
