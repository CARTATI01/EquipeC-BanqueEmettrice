package ma.cartati.reconciliation.audit.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent.Actor;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent.Reason;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent.Resource;
import ma.cartati.reconciliation.audit.enums.AuditAction;
import ma.cartati.reconciliation.audit.enums.AuditOutcome;

@Schema(requiredProperties = {"id", "actorType", "action", "resourceType", "occurredAt", "outcome"})
public record ReconciliationAuditEventResponse(UUID id, Actor actorType, @Schema(nullable = true) UUID actorId,
        AuditAction action, Resource resourceType, @Schema(nullable = true) UUID resourceId,
        Instant occurredAt, AuditOutcome outcome, @Schema(nullable = true) Reason reasonCode) {

    public static ReconciliationAuditEventResponse from(ReconciliationAuditEvent event) {
        return new ReconciliationAuditEventResponse(event.id(), event.actor(), event.actorId(), event.action(),
                event.resource(), event.resourceId(), event.occurredAt(), event.outcome(), event.reason());
    }
}
