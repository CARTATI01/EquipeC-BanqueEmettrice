package ma.cartati.issuer.audit.controller;

import io.swagger.v3.oas.annotations.Operation;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ma.cartati.issuer.audit.enums.*;
import ma.cartati.issuer.audit.repository.AuditEventFilter;
import ma.cartati.issuer.audit.repository.AuditEventView;
import ma.cartati.issuer.audit.service.AuditEventReader;
import ma.cartati.issuer.common.HttpInputs;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/audit/events")
public class AuditEventController {
    private final AuditEventReader reader;

    public AuditEventController(AuditEventReader reader) {
        this.reader = reader;
    }

    @GetMapping
    @Operation(operationId = "listAuditEvents", tags = "Audit", description = "ADMIN uniquement. Tri occurredAt DESC, id DESC.")
    public ResponseEntity<AuditPage> list(@RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to, @RequestParam(required = false) String actorId,
            @RequestParam(required = false) AuditActorRole actorRole, @RequestParam(required = false) AuditAction action,
            @RequestParam(required = false) AuditResourceType resourceType,
            @RequestParam(required = false) String resourceId, @RequestParam(required = false) AuditOutcome outcome,
            @RequestParam(defaultValue = "0") int offset, @RequestParam(defaultValue = "25") int limit) {
        var filter = new AuditEventFilter(optionalUuid(actorId), actorRole, action, resourceType,
                optionalUuid(resourceId), outcome, null, from, to);
        var rows = reader.findPage(filter, offset, limit);
        var items = rows.stream().limit(limit).map(AuditItem::from).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new AuditPage(items, offset, limit, rows.size() > limit));
    }

    @GetMapping("/{id}")
    @Operation(operationId = "getAuditEvent", tags = "Audit", description = "ADMIN uniquement.")
    public ResponseEntity<AuditDetail> detail(@PathVariable String id) {
        var event = reader.findById(HttpInputs.uuid(id)).orElseThrow(AuditEventNotFound::new);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new AuditDetail(AuditItem.from(event), event.reasonCode(), event.businessReasonCode()));
    }

    private static UUID optionalUuid(String value) {
        return value == null ? null : HttpInputs.uuid(value);
    }

    public record AuditPage(List<AuditItem> items, int offset, int limit, boolean hasMore) {}

    public record AuditItem(UUID id, UUID actorId, AuditActorRole actorRole, AuditAction action,
            AuditResourceType resourceType, UUID resourceId, Instant occurredAt, AuditOutcome outcome) {
        static AuditItem from(AuditEventView event) {
            return new AuditItem(event.id(), event.actorId(), event.actorRole(), event.action(),
                    event.resourceType(), event.resourceId(), event.occurredAt(), event.outcome());
        }
    }

    public record AuditDetail(AuditItem event, AuditReasonCode reasonCode, AuditBusinessReason businessReasonCode) {}

    public static final class AuditEventNotFound extends RuntimeException {}
}
