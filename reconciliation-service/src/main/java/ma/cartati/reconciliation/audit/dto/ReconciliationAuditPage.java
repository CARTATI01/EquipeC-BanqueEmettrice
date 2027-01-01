package ma.cartati.reconciliation.audit.dto;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(requiredProperties = {"items", "offset", "limit", "hasMore"})
public record ReconciliationAuditPage(List<ReconciliationAuditEventResponse> items,
        @Schema(minimum = "0") long offset, @Schema(minimum = "1", maximum = "100") int limit, boolean hasMore) {}
