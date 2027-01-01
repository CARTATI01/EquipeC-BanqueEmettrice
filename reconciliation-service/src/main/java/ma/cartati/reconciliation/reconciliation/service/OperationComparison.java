package ma.cartati.reconciliation.reconciliation.service;

import java.util.EnumSet;
import java.util.Set;
import ma.cartati.reconciliation.compensation.entity.CompensationEntry;
import ma.cartati.reconciliation.discrepancy.enums.DiscrepancyType;
import ma.cartati.reconciliation.reconciliation.entity.LedgerSnapshot;

/** Compare two occurrences already identified as the same operation. */
final class OperationComparison {
    private OperationComparison() {}

    static Set<DiscrepancyType> differences(CompensationEntry expected, LedgerSnapshot actual) {
        if (!expected.getOperationId().equals(actual.getOperationId())) {
            throw new IllegalArgumentException("Unrelated operation references");
        }
        var differences = EnumSet.noneOf(DiscrepancyType.class);
        if (!expected.getTransactionId().equals(actual.getTransactionId())) {
            differences.add(DiscrepancyType.TRANSACTION_MISMATCH);
        }
        if (expected.getType() != actual.getType()) {
            differences.add(DiscrepancyType.OPERATION_TYPE_MISMATCH);
        }
        if (!expected.getCurrency().equals(actual.getCurrency())) {
            differences.add(DiscrepancyType.CURRENCY_MISMATCH);
        } else if (expected.getAmount().compareTo(actual.getAmount()) != 0) {
            differences.add(DiscrepancyType.AMOUNT_MISMATCH);
        }
        return Set.copyOf(differences);
    }
}
