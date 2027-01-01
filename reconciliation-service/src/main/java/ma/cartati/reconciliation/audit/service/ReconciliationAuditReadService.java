package ma.cartati.reconciliation.audit.service;

import java.util.List;
import java.util.UUID;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent;
import ma.cartati.reconciliation.audit.repository.ReconciliationAuditRepository;
import ma.cartati.reconciliation.audit.repository.ReconciliationAuditRepository.Filter;
import ma.cartati.reconciliation.integration.client.BatchAdminUserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReconciliationAuditReadService {
    private final BatchAdminUserService users;
    private final ReconciliationAuditRepository events;

    ReconciliationAuditReadService(BatchAdminUserService users, ReconciliationAuditRepository events) {
        this.users = users;
        this.events = events;
    }

    @Transactional(readOnly = true)
    public Result list(String bearer, Filter filter, long offset, int limit) {
        users.requireAdmin(bearer);
        if (limit < 1 || limit > 100 || offset < 0 || filter == null
                || (filter.from() != null && filter.to() != null && !filter.from().isBefore(filter.to()))) {
            throw new IllegalArgumentException("Invalid audit filters or pagination");
        }
        var rows = events.find(filter, offset, limit + 1);
        return new Result(List.copyOf(rows.subList(0, Math.min(limit, rows.size()))), rows.size() > limit);
    }

    @Transactional(readOnly = true)
    public ReconciliationAuditEvent detail(String bearer, UUID id) {
        users.requireAdmin(bearer);
        return events.findById(id).orElseThrow(NotFound::new);
    }

    public record Result(List<ReconciliationAuditEvent> items, boolean hasMore) {}

    public static final class NotFound extends RuntimeException {}
}
