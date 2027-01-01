package ma.cartati.reconciliation.report;

import static org.assertj.core.api.Assertions.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import ma.cartati.reconciliation.compensation.entity.CompensationEntry;
import ma.cartati.reconciliation.compensation.entity.CompensationFile;
import ma.cartati.reconciliation.compensation.enums.CompensationEntryType;
import ma.cartati.reconciliation.reconciliation.entity.LedgerSnapshot;
import ma.cartati.reconciliation.reconciliation.entity.ReconciliationBatch;
import ma.cartati.reconciliation.reconciliation.service.ReconciliationMatcher;
import ma.cartati.reconciliation.report.dto.ReportResponse;
import ma.cartati.reconciliation.report.entity.ReconciliationReport;
import ma.cartati.reconciliation.report.service.ReportGenerator;
import org.junit.jupiter.api.Test;

class ReportResponseTests {
    private final ReconciliationBatch batch = new ReconciliationBatch(
            new CompensationFile("F1", LocalDate.of(2026, 12, 30), List.of(), Instant.EPOCH), Instant.EPOCH);

    @Test
    void signedNetAndDifferenceAreExactCents() {
        var response = ReportResponse.from(new ReconciliationReport(batch, "MAD", BigDecimal.ONE,
                new BigDecimal("1.01"), BigDecimal.ZERO, new BigDecimal("5.24"), 0, 2, Instant.EPOCH));
        assertThat(response.batchId()).isEqualTo(batch.getId());
        assertThat(response.capturedExpected()).isEqualTo(100L);
        assertThat(response.refundedExpected()).isEqualTo(101L);
        assertThat(response.totalExpected()).isEqualTo(-1L);
        assertThat(response.totalActual()).isEqualTo(-524L);
        assertThat(response.totalDifference()).isEqualTo(-523L);
    }

    @Test
    void combinesMatchedCaptureAndRefundWithIssuerOnlyRefund() {
        var day = LocalDate.of(2026, 12, 30);
        var file = new CompensationFile("F2", day, List.of(
                new CompensationEntry.Input("CAP", "TX", BigDecimal.TEN, "MAD", CompensationEntryType.CAPTURE),
                new CompensationEntry.Input("R1", "TX", BigDecimal.ONE, "MAD", CompensationEntryType.REFUND)), Instant.EPOCH);
        file.validate();
        var execution = new ReconciliationBatch(file, Instant.EPOCH);
        var ledger = List.of(
                new LedgerSnapshot("S", "CAP", "TX", CompensationEntryType.CAPTURE, LedgerSnapshot.Direction.DEBIT,
                        LedgerSnapshot.TransactionStatus.REMBOURSEE, BigDecimal.TEN, "MAD", Instant.EPOCH),
                new LedgerSnapshot("S", "R1", "TX", CompensationEntryType.REFUND, LedgerSnapshot.Direction.CREDIT,
                        LedgerSnapshot.TransactionStatus.REMBOURSEE, BigDecimal.ONE, "MAD", Instant.EPOCH),
                new LedgerSnapshot("S", "R2", "TX", CompensationEntryType.REFUND, LedgerSnapshot.Direction.CREDIT,
                        LedgerSnapshot.TransactionStatus.REMBOURSEE, new BigDecimal("9"), "MAD", Instant.EPOCH));
        var comparison = new ReconciliationMatcher().compare(execution, day, ledger, Instant.EPOCH);
        var reports = ReportGenerator.generate(execution, comparison, Instant.EPOCH);
        assertThat(reports).hasSize(1);
        var report = ReportResponse.from(reports.getFirst());
        assertThat(report.matchedCount()).isEqualTo(2);
        assertThat(report.discrepancyCount()).isOne();
        assertThat(report.refundedExpected()).isEqualTo(100);
        assertThat(report.refundedActual()).isEqualTo(1000);
        assertThat(report.totalActual()).isZero();
        assertThat(report.totalDifference()).isEqualTo(-900);
    }

    @Test
    void refusesOverflowEvenWhenBothSeparateNetsFitInt64() {
        var max = BigDecimal.valueOf(Long.MAX_VALUE, 2);
        var report = new ReconciliationReport(batch, "MAD", BigDecimal.ZERO, max, max, BigDecimal.ZERO,
                0, 2, Instant.EPOCH);
        assertThatExceptionOfType(ArithmeticException.class).isThrownBy(() -> ReportResponse.from(report));
    }
}
