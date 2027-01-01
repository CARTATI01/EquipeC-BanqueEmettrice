package ma.cartati.reconciliation.reconciliation.service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import ma.cartati.reconciliation.compensation.entity.CompensationEntry;
import ma.cartati.reconciliation.compensation.enums.CompensationFileStatus;
import ma.cartati.reconciliation.discrepancy.entity.Discrepancy;
import ma.cartati.reconciliation.discrepancy.enums.DiscrepancyType;
import ma.cartati.reconciliation.reconciliation.entity.LedgerSnapshot;
import ma.cartati.reconciliation.reconciliation.entity.ReconciliationBatch;
import ma.cartati.reconciliation.reconciliation.entity.ReconciliationResult;
import org.springframework.stereotype.Component;

/** Compares a validated file against a complete ledger for the same business day. */
@Component
public class ReconciliationMatcher {
    public record Comparison(List<ReconciliationResult> results, List<Discrepancy> discrepancies) {
        public Comparison {
            results = List.copyOf(results);
            discrepancies = List.copyOf(discrepancies);
        }
    }

    /** No partial comparison may be published when identity is ambiguous. */
    public static final class AmbiguousOperations extends IllegalStateException {
        private final Set<String> references;

        private AmbiguousOperations(Set<String> references) {
            super("Ambiguous operation references");
            this.references = Set.copyOf(references);
        }

        public Set<String> references() { return references; }
    }

    public Comparison compare(ReconciliationBatch batch, LocalDate ledgerDay,
                              List<LedgerSnapshot> completeLedger, Instant recordedAt) {
        var file = batch.getFile();
        if (file.getStatus() != CompensationFileStatus.VALIDATED || !file.getBusinessDate().equals(ledgerDay)) {
            throw new IllegalArgumentException("Validated file and corresponding ledger day required");
        }
        Objects.requireNonNull(recordedAt);
        Objects.requireNonNull(completeLedger);
        var expected = new LinkedHashMap<String, CompensationEntry>();
        var actual = new LinkedHashMap<String, LedgerSnapshot>();
        var ambiguous = new LinkedHashSet<String>();
        for (var entry : file.getEntries()) {
            if (expected.putIfAbsent(entry.getOperationId(), entry) != null) ambiguous.add(entry.getOperationId());
        }
        for (var row : completeLedger) {
            if (actual.putIfAbsent(row.getOperationId(), row) != null) ambiguous.add(row.getOperationId());
        }
        if (!ambiguous.isEmpty()) throw new AmbiguousOperations(ambiguous);

        var results = new ArrayList<ReconciliationResult>();
        var discrepancies = new ArrayList<Discrepancy>();
        var references = new LinkedHashSet<>(expected.keySet());
        references.addAll(actual.keySet());
        for (String reference : references) {
            var entry = expected.get(reference);
            var row = actual.get(reference);
            Set<DiscrepancyType> differences;
            if (entry == null) differences = Set.of(DiscrepancyType.MISSING_IN_CLEARING);
            else if (row == null) differences = Set.of(DiscrepancyType.MISSING_IN_ISSUER);
            else differences = OperationComparison.differences(entry, row);
            var result = new ReconciliationResult(batch, entry, row, differences.isEmpty(), recordedAt);
            results.add(result);
            for (var type : differences) discrepancies.add(new Discrepancy(result, type, recordedAt));
        }
        return new Comparison(results, discrepancies);
    }
}
