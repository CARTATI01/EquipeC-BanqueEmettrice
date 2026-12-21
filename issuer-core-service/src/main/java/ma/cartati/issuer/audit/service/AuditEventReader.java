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
    private final AuditEventRepository events;
    private final AuditActorContext actors;

    AuditEventReader(AuditEventRepository events, AuditActorContext actors) {
        this.events = events;
        this.actors = actors;
    }

    @Transactional(readOnly = true)
    public List<AuditEventView> find(AuditEventFilter filter, int offset, int limit) {
        if (actors.requireActor().role() != AuditActorRole.ADMIN) {
            throw new AccessDeniedException("Administrative audit access required");
        }
        return events.find(filter, offset, limit);
    }
}
