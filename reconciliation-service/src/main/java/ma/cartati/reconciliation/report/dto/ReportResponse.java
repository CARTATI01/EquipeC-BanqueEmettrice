package ma.cartati.reconciliation.report.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.UUID;
import ma.cartati.reconciliation.report.entity.ReconciliationReport;

@Schema(name = "Report", description = "Montants en centimes. Attendu B, constaté C, différence C moins B.",
        requiredProperties = {"batchId", "currency", "capturedExpected", "refundedExpected", "capturedActual",
                "refundedActual", "totalExpected", "totalActual", "totalDifference", "matchedCount", "discrepancyCount"})
public record ReportResponse(UUID batchId, String currency, long capturedExpected, long refundedExpected,
        long capturedActual, long refundedActual, long totalExpected, long totalActual, long totalDifference,
        long matchedCount, long discrepancyCount) {

    public static ReportResponse from(ReconciliationReport report) {
        return new ReportResponse(report.getBatch().getId(), report.getCurrency(),
                cents(report.getCapturedExpected()), cents(report.getRefundedExpected()),
                cents(report.getCapturedActual()), cents(report.getRefundedActual()),
                cents(report.getTotalExpected()), cents(report.getTotalActual()), cents(report.getTotalDifference()),
                report.getMatchedCount(), report.getDiscrepancyCount());
    }

    private static long cents(BigDecimal amount) {
        return amount.movePointRight(2).longValueExact();
    }
}
