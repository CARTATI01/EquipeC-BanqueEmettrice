package ma.cartati.reconciliation.audit.service;

import java.time.Instant;
import java.util.UUID;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent.Actor;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent.Reason;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent.Resource;
import ma.cartati.reconciliation.audit.enums.AuditAction;
import ma.cartati.reconciliation.audit.enums.AuditOutcome;
import ma.cartati.reconciliation.audit.repository.ReconciliationAuditRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReconciliationAuditWriter {
    private final ReconciliationAuditRepository events;

    ReconciliationAuditWriter(ReconciliationAuditRepository events) {
        this.events = events;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordResolution(UUID discrepancy, UUID admin, Instant time, String comment,
                                 String keyHash, String requestHash) {
        events.insertResolution(discrepancy, admin, time, comment, keyHash, requestHash);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(Actor actor, UUID actorId, AuditAction action, Resource resource, UUID resourceId,
            AuditOutcome outcome, Reason reason) {
        events.insert(new ReconciliationAuditEvent(UUID.randomUUID(), actor, actorId, action, resource,
                resourceId, Instant.now(), outcome, reason));
    }
}
