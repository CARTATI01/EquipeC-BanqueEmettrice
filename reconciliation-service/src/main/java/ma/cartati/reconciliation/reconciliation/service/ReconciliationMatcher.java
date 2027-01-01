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
        var expected = new LinkedHashMap<String, List<CompensationEntry>>();
        var actual = new LinkedHashMap<String, LedgerSnapshot>();
        var ambiguous = new LinkedHashSet<String>();
        for (var entry : file.getEntries()) {
            var group = expected.computeIfAbsent(entry.getOperationId(), ignored -> new ArrayList<>());
            if (!group.isEmpty() && !identical(group.getFirst(), entry)) ambiguous.add(entry.getOperationId());
            group.add(entry);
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
            var group = expected.getOrDefault(reference, List.of());
            var entry = group.isEmpty() ? null : group.getFirst();
            var row = actual.get(reference);
            if (group.size() > 1) {
                // The first B position anchors group findings. No occurrence is classified as matched.
                var anchor = new ReconciliationResult(batch, entry, row, false, recordedAt);
                results.add(anchor);
                discrepancies.add(new Discrepancy(anchor, DiscrepancyType.DUPLICATE, recordedAt));
                if (row == null) {
                    discrepancies.add(new Discrepancy(anchor, DiscrepancyType.MISSING_IN_ISSUER, recordedAt));
                } else {
                    for (var type : OperationComparison.differences(entry, row)) {
                        discrepancies.add(new Discrepancy(anchor, type, recordedAt));
                    }
                }
                for (int index = 1; index < group.size(); index++) {
                    results.add(new ReconciliationResult(batch, group.get(index), null, false, recordedAt));
                }
                continue;
            }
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

    private static boolean identical(CompensationEntry a, CompensationEntry b) {
        return a.getTransactionId().equals(b.getTransactionId()) && a.getType() == b.getType()
                && a.getCurrency().equals(b.getCurrency()) && a.getAmount().compareTo(b.getAmount()) == 0;
    }
}
