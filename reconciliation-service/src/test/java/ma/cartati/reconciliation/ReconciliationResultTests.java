package ma.cartati.reconciliation;

import static org.assertj.core.api.Assertions.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import ma.cartati.reconciliation.compensation.entity.CompensationEntry;
import ma.cartati.reconciliation.compensation.entity.CompensationFile;
import ma.cartati.reconciliation.compensation.enums.CompensationEntryType;
import ma.cartati.reconciliation.discrepancy.entity.Discrepancy;
import ma.cartati.reconciliation.discrepancy.enums.DiscrepancyType;
import ma.cartati.reconciliation.reconciliation.entity.LedgerSnapshot;
import ma.cartati.reconciliation.reconciliation.entity.ReconciliationBatch;
import ma.cartati.reconciliation.reconciliation.entity.ReconciliationResult;
import ma.cartati.reconciliation.report.entity.ReconciliationReport;
import org.junit.jupiter.api.Test;

class ReconciliationResultTests {
    private static final Instant NOW = Instant.parse("2026-12-30T12:00:00Z");
    private final CompensationFile file = file("F1");
    private final ReconciliationBatch batch = new ReconciliationBatch(file, NOW);
    private final CompensationEntry entry = file.getEntries().getFirst();

    private static CompensationFile file(String id) {
        return new CompensationFile(id, LocalDate.of(2026, 12, 30), List.of(
                new CompensationEntry.Input("CAP1", "TX1", BigDecimal.ONE, "MAD", CompensationEntryType.CAPTURE)), NOW);
    }

    private static LedgerSnapshot capture(String source, BigDecimal amount) {
        return new LedgerSnapshot(source, "CAP1", "TX1", CompensationEntryType.CAPTURE,
                LedgerSnapshot.Direction.DEBIT, LedgerSnapshot.TransactionStatus.REMBOURSEE, amount, "MAD", NOW);
    }

    @Test
    void requiresAStableIdentityAndExactNonNegativeCents() {
        assertThatIllegalArgumentException().isThrownBy(() -> capture(null, BigDecimal.ONE));
        assertThatIllegalArgumentException().isThrownBy(() -> capture("S1", BigDecimal.ONE.negate()));
        assertThatExceptionOfType(ArithmeticException.class).isThrownBy(() -> capture("S1", new BigDecimal("0.001")));
        assertThatExceptionOfType(ArithmeticException.class).isThrownBy(() -> capture("S1", new BigDecimal("92233720368547758.08")));
        assertThatIllegalArgumentException().isThrownBy(() -> new LedgerSnapshot("S1", "R1", "TX1",
                CompensationEntryType.REFUND, LedgerSnapshot.Direction.DEBIT,
                LedgerSnapshot.TransactionStatus.CAPTUREE, BigDecimal.ONE, "MAD", NOW));
    }

    @Test
    void matchedResultRequiresTwoConsistentSourcesAndCannotCarryAnAnomaly() {
        var ledger = capture("S1", BigDecimal.ONE);
        var result = new ReconciliationResult(batch, entry, ledger, true, NOW);
        assertThatIllegalArgumentException().isThrownBy(() -> new Discrepancy(result, DiscrepancyType.DUPLICATE, NOW));
        assertThatIllegalArgumentException().isThrownBy(() -> new ReconciliationResult(batch, null, null, false, NOW));
        assertThatIllegalArgumentException().isThrownBy(() -> new ReconciliationResult(batch, entry, null, true, NOW));
        assertThatIllegalArgumentException().isThrownBy(() -> new ReconciliationResult(batch, entry,
                capture("S1", BigDecimal.TEN), true, NOW));
        assertThatIllegalArgumentException().isThrownBy(() -> new ReconciliationResult(batch,
                file("F2").getEntries().getFirst(), null, false, NOW));
    }

    @Test
    void refundDifferenceInvertsItsSignInTheNet() {
        var report = new ReconciliationReport(batch, "MAD", BigDecimal.ZERO, new BigDecimal("5.00"),
                BigDecimal.ZERO, new BigDecimal("7.00"), 0, 1, NOW);
        assertThat(report.getTotalExpected()).isEqualByComparingTo("-5");
        assertThat(report.getTotalActual()).isEqualByComparingTo("-7");
        assertThat(report.getTotalDifference()).isEqualByComparingTo("-2");
        assertThatExceptionOfType(ArithmeticException.class).isThrownBy(() -> new ReconciliationReport(
                batch, "MAD", new BigDecimal("0.001"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 0, 1, NOW));
        assertThatIllegalArgumentException().isThrownBy(() -> new ReconciliationReport(
                batch, "MAD", BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, -1, 1, NOW));
    }
}
