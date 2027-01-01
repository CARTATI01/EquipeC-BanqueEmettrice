package ma.cartati.reconciliation.discrepancy;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import ma.cartati.reconciliation.compensation.entity.CompensationEntry;
import ma.cartati.reconciliation.compensation.entity.CompensationFile;
import ma.cartati.reconciliation.compensation.enums.CompensationEntryType;
import ma.cartati.reconciliation.discrepancy.entity.Discrepancy;
import ma.cartati.reconciliation.discrepancy.enums.DiscrepancyType;
import ma.cartati.reconciliation.discrepancy.mapper.DiscrepancyMapper;
import ma.cartati.reconciliation.reconciliation.entity.LedgerSnapshot;
import ma.cartati.reconciliation.reconciliation.entity.ReconciliationBatch;
import ma.cartati.reconciliation.reconciliation.entity.ReconciliationResult;
import org.junit.jupiter.api.Test;

class DiscrepancyMapperTests {
    private final CompensationFile file = new CompensationFile("F", LocalDate.of(2026,12,30), List.of(
            new CompensationEntry.Input("OP", "TX", BigDecimal.ZERO, "MAD", CompensationEntryType.CAPTURE)), Instant.EPOCH);
    private final ReconciliationBatch batch = new ReconciliationBatch(file, Instant.EPOCH);
    private final LedgerSnapshot ledger = new LedgerSnapshot("S", "OP", "OTHER", CompensationEntryType.CAPTURE,
            LedgerSnapshot.Direction.DEBIT, LedgerSnapshot.TransactionStatus.CAPTUREE, BigDecimal.ONE, "EUR", Instant.EPOCH);

    @Test
    void distinguishesZeroFromMissingAndNeverInventsDifference() {
        var onlyB = new ReconciliationResult(batch, file.getEntries().getFirst(), null, false, Instant.EPOCH);
        var b = DiscrepancyMapper.response(new Discrepancy(onlyB, DiscrepancyType.MISSING_IN_ISSUER, Instant.EPOCH));
        assertThat(b.expectedAmount()).isZero();
        assertThat(b.actualAmount()).isNull();
        assertThat(b.difference()).isNull();
        var onlyC = new ReconciliationResult(batch, null, ledger, false, Instant.EPOCH);
        var c = DiscrepancyMapper.response(new Discrepancy(onlyC, DiscrepancyType.MISSING_IN_CLEARING, Instant.EPOCH));
        assertThat(c.expectedAmount()).isNull();
        assertThat(c.actualAmount()).isEqualTo(100L);
        assertThat(c.currency()).isEqualTo("EUR");
        assertThat(c.difference()).isNull();
    }

    @Test
    void avoidsPresentingDifferentCurrenciesOrTransactionsAsShared() {
        var pair = new ReconciliationResult(batch, file.getEntries().getFirst(), ledger, false, Instant.EPOCH);
        var response = DiscrepancyMapper.response(new Discrepancy(pair, DiscrepancyType.CURRENCY_MISMATCH, Instant.EPOCH));
        assertThat(response.currency()).isNull();
        assertThat(response.transactionId()).isNull();
        assertThat(response.difference()).isNull();
    }
}
