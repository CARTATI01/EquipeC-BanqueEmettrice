package ma.cartati.reconciliation.compensation.service;

import java.math.BigInteger;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import ma.cartati.reconciliation.compensation.dto.CompensationImportRequest.Entry;
import ma.cartati.reconciliation.compensation.service.CompensationIntegrityDecoder.Evidence;
import ma.cartati.reconciliation.compensation.service.CompensationIntegrityDecoder.Totals;

record CompensationBusinessSummary(long lineCount, Map<String, Totals> byCurrency) {
    private static final Totals ZERO = new Totals(BigInteger.ZERO, BigInteger.ZERO);

    CompensationBusinessSummary {
        byCurrency = Map.copyOf(byCurrency);
    }

    static CompensationBusinessSummary calculate(List<Entry> entries) {
        var totals = new HashMap<String, Totals>();
        for (var entry : entries) {
            var previous = totals.getOrDefault(entry.currency(), ZERO);
            var amount = BigInteger.valueOf(entry.amount());
            var next = switch (entry.type()) {
                case CAPTURE -> new Totals(previous.captures().add(amount), previous.refunds());
                case REFUND -> new Totals(previous.captures(), previous.refunds().add(amount));
            };
            totals.put(entry.currency(), next);
        }
        return new CompensationBusinessSummary(entries.size(), totals);
    }

    void verify(Evidence evidence) {
        if (lineCount != evidence.lineCount() || !byCurrency.equals(evidence.totals())) {
            throw new InvalidCompensationIntegrity();
        }
    }
}
