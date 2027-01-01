package ma.cartati.reconciliation.report.service;

import java.util.UUID;
import ma.cartati.reconciliation.report.dto.ReportResponse;
import ma.cartati.reconciliation.report.repository.ReconciliationReportRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReportService {
    public static final class Missing extends RuntimeException {}
    public static final class Conflict extends RuntimeException {}

    private final ReconciliationReportRepository reports;

    public ReportService(ReconciliationReportRepository reports) {
        this.reports = reports;
    }

    @Transactional(readOnly = true)
    public ReportResponse get(UUID batchId) {
        var rows = reports.findTop2ByBatch_IdOrderByCurrencyAsc(batchId);
        if (rows.isEmpty()) throw new Missing();
        if (rows.size() > 1) throw new Conflict();
        try {
            return ReportResponse.from(rows.getFirst());
        } catch (ArithmeticException overflow) {
            throw new Conflict();
        }
    }
}
