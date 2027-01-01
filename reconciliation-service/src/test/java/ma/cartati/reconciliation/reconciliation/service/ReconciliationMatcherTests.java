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
import ma.cartati.reconciliation.compensation.enums.CompensationEntryType;
import ma.cartati.reconciliation.discrepancy.entity.Discrepancy;
import ma.cartati.reconciliation.reconciliation.entity.LedgerSnapshot;
import ma.cartati.reconciliation.reconciliation.entity.ReconciliationBatch;
import ma.cartati.reconciliation.reconciliation.entity.ReconciliationResult;
import org.junit.jupiter.api.Test;

class ReconciliationMatcherTests {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 30);
    private static final Instant NOW = Instant.parse("2026-12-31T00:05:00Z");
    private final ReconciliationMatcher matcher = new ReconciliationMatcher();

    private static CompensationEntry.Input line(String id, CompensationEntryType type, String amount) {
        return new CompensationEntry.Input(id, "TX", new BigDecimal(amount), "MAD", type);
    }

    private static LedgerSnapshot row(CompensationEntry.Input line) {
        return new LedgerSnapshot("S1", line.operationId(), line.transactionId(), line.type(),
                line.type() == CAPTURE ? LedgerSnapshot.Direction.DEBIT : LedgerSnapshot.Direction.CREDIT,
                LedgerSnapshot.TransactionStatus.REMBOURSEE, line.amount(), line.currency(), NOW.minusSeconds(600));
    }

    private static ReconciliationBatch batch(CompensationEntry.Input... lines) {
        var file = new CompensationFile("B1", DAY, List.of(lines), NOW);
        file.validate();
        return new ReconciliationBatch(file, NOW);
    }

    @Test
    void matchesCaptureAndTwoRefundsByExactReferenceRegardlessOfOrder() {
        var cap = line("C", CAPTURE, "100");
        var first = line("R1", REFUND, "30");
        var last = line("R2", REFUND, "70");
        var result = matcher.compare(batch(cap, first, last), DAY, List.of(row(last), row(cap), row(first)), NOW);
        assertThat(result.results()).hasSize(3).allMatch(ReconciliationResult::isMatched);
        assertThat(result.results()).extracting(r -> r.getLedger().getOperationId()).containsExactly("C", "R1", "R2");
        assertThat(result.discrepancies()).isEmpty();
    }

    @Test
    void distinguishesBothMissingSidesEvenForEqualAmounts() {
        var result = matcher.compare(batch(line("001", CAPTURE, "10")), DAY,
                List.of(row(line("1", CAPTURE, "10"))), NOW);
        assertThat(result.results()).hasSize(2).noneMatch(ReconciliationResult::isMatched);
        assertThat(result.discrepancies()).extracting(Discrepancy::getType)
                .containsExactly(MISSING_IN_ISSUER, MISSING_IN_CLEARING);
    }

    @Test
    void oppositeAmountErrorsDoNotCancelOut() {
        var result = matcher.compare(batch(line("A", CAPTURE, "8"), line("B", CAPTURE, "2")), DAY,
                List.of(row(line("A", CAPTURE, "7")), row(line("B", CAPTURE, "3"))), NOW);
        assertThat(result.discrepancies()).extracting(Discrepancy::getType)
                .containsExactly(AMOUNT_MISMATCH, AMOUNT_MISMATCH);
    }

    @Test
    void refusesAmbiguityOnEitherSideWithoutDiscardingOriginalRows() {
        var a = line("A", CAPTURE, "5");
        var b = line("B", REFUND, "2");
        var batch = batch(a, line("A", CAPTURE, "6"), b);
        assertThatThrownBy(() -> matcher.compare(batch, DAY, List.of(row(a), row(b), row(b)), NOW))
                .isInstanceOfSatisfying(ReconciliationMatcher.AmbiguousOperations.class,
                        error -> assertThat(error.references()).containsExactlyInAnyOrder("A", "B"));
        assertThat(batch.getFile().getEntries()).hasSize(3);
    }

    @Test
    void identicalSwitchLinesProduceOneGroupFindingAndKeepEveryOccurrence() {
        var a = line("A", CAPTURE, "100");
        var result = matcher.compare(batch(a, a), DAY, List.of(row(a)), NOW);
        assertThat(result.results()).hasSize(2).noneMatch(ReconciliationResult::isMatched);
        assertThat(result.results()).extracting(r -> r.getEntry().getPosition()).containsExactly(0, 1);
        assertThat(result.discrepancies()).extracting(Discrepancy::getType).containsExactly(DUPLICATE);
        var absent = matcher.compare(batch(a, a), DAY, List.of(), NOW);
        assertThat(absent.discrepancies()).extracting(Discrepancy::getType)
                .containsExactlyInAnyOrder(DUPLICATE, MISSING_IN_ISSUER);
    }

    @Test
    void requiresValidatedFileAndSameDayAndDistinguishesEmptyFromUnavailable() {
        var pending = new ReconciliationBatch(new CompensationFile("F", DAY, List.of(), NOW), NOW);
        assertThatIllegalArgumentException().isThrownBy(() -> matcher.compare(pending, DAY, List.of(), NOW));
        assertThatIllegalArgumentException().isThrownBy(() -> matcher.compare(batch(), DAY.plusDays(1), List.of(), NOW));
        assertThatNullPointerException().isThrownBy(() -> matcher.compare(batch(), DAY, null, NOW));
        assertThat(matcher.compare(batch(), DAY, List.of(), NOW).results()).isEmpty();
    }
}
