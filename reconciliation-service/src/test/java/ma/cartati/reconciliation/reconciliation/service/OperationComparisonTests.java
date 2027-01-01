package ma.cartati.reconciliation.reconciliation.service;

import static ma.cartati.reconciliation.compensation.enums.CompensationEntryType.*;
import static ma.cartati.reconciliation.discrepancy.enums.DiscrepancyType.*;
import static org.assertj.core.api.Assertions.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import ma.cartati.reconciliation.compensation.entity.CompensationEntry;
import ma.cartati.reconciliation.compensation.entity.CompensationFile;
import ma.cartati.reconciliation.reconciliation.entity.LedgerSnapshot;
import org.junit.jupiter.api.Test;

class OperationComparisonTests {
    private final CompensationEntry expected = new CompensationFile("FILE-1", LocalDate.of(2026, 12, 30),
            List.of(new CompensationEntry.Input("001", "TX", new BigDecimal("10.00"), "MAD", CAPTURE)),
            Instant.EPOCH).getEntries().getFirst();

    @Test
    void refundedCaptureIsStillAValidCapture() {
        var actual = new LedgerSnapshot("S", "001", "TX", CAPTURE, LedgerSnapshot.Direction.DEBIT,
                LedgerSnapshot.TransactionStatus.REMBOURSEE, BigDecimal.TEN, "MAD", Instant.EPOCH);
        assertThat(OperationComparison.differences(expected, actual)).isEmpty();
    }

    @Test
    void collectsEveryComparableDifferenceIncludingOneCent() {
        var actual = new LedgerSnapshot("S", "001", "tx", REFUND, LedgerSnapshot.Direction.CREDIT,
                LedgerSnapshot.TransactionStatus.CAPTUREE, new BigDecimal("10.01"), "MAD", Instant.EPOCH);
        assertThat(OperationComparison.differences(expected, actual))
                .containsExactlyInAnyOrder(TRANSACTION_MISMATCH, OPERATION_TYPE_MISMATCH, AMOUNT_MISMATCH);
    }

    @Test
    void neverComparesAmountsInDifferentCurrencies() {
        var actual = new LedgerSnapshot("S", "001", "TX", CAPTURE, LedgerSnapshot.Direction.DEBIT,
                LedgerSnapshot.TransactionStatus.CAPTUREE, BigDecimal.ONE, "EUR", Instant.EPOCH);
        assertThat(OperationComparison.differences(expected, actual)).containsExactly(CURRENCY_MISMATCH);
    }

    @Test
    void leadingZerosAreSignificant() {
        var actual = new LedgerSnapshot("S", "1", "TX", CAPTURE, LedgerSnapshot.Direction.DEBIT,
                LedgerSnapshot.TransactionStatus.CAPTUREE, BigDecimal.TEN, "MAD", Instant.EPOCH);
        assertThatIllegalArgumentException().isThrownBy(() -> OperationComparison.differences(expected, actual));
    }
}
