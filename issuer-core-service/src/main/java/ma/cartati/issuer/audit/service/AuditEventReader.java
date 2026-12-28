package ma.cartati.issuer.audit.service;

import java.util.List;
import ma.cartati.issuer.audit.enums.AuditActorRole;
import ma.cartati.issuer.audit.repository.AuditEventFilter;
import ma.cartati.issuer.audit.repository.AuditEventRepository;
import ma.cartati.issuer.audit.repository.AuditEventView;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuditEventReader {
    private static final org.slf4j.Logger SECURITY = org.slf4j.LoggerFactory.getLogger("security.audit-access");
    private final AuditEventRepository events;
    private final AuditActorContext actors;

    AuditEventReader(AuditEventRepository events, AuditActorContext actors) {
        this.events = events;
        this.actors = actors;
    }

    @Transactional(readOnly = true)
    public List<AuditEventView> find(AuditEventFilter filter, int offset, int limit) {
        requireAdmin();
        return events.find(filter, offset, limit);
    }

    @Transactional(readOnly = true)
    public List<AuditEventView> findPage(AuditEventFilter filter, int offset, int limit) {
        var actor = requireAdmin();
        var rows = events.findWithLookahead(filter, offset, limit);
        SECURITY.info("audit_list actorId={}", actor.id());
        return rows;
    }

    @Transactional(readOnly = true)
    public java.util.Optional<AuditEventView> findById(java.util.UUID id) {
        var actor = requireAdmin();
        var event = events.findById(id);
        SECURITY.info("audit_detail actorId={} eventId={} found={}", actor.id(), id, event.isPresent());
        return event;
    }

    private AuditActorContext.Actor requireAdmin() {
        var actor = actors.requireActor();
        if (actor.role() != AuditActorRole.ADMIN) {
            throw new AccessDeniedException("Administrative audit access required");
        }
        return actor;
    }
}
