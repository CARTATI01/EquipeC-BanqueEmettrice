package ma.cartati.reconciliation.report.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.TreeMap;
import ma.cartati.reconciliation.compensation.enums.CompensationEntryType;
import ma.cartati.reconciliation.reconciliation.entity.ReconciliationBatch;
import ma.cartati.reconciliation.reconciliation.service.ReconciliationMatcher.Comparison;
import ma.cartati.reconciliation.report.entity.ReconciliationReport;

public final class ReportGenerator {
    private ReportGenerator() {}

    private static final class Gross {
        private BigDecimal captured = BigDecimal.ZERO;
        private BigDecimal refunded = BigDecimal.ZERO;

        void add(CompensationEntryType type, BigDecimal amount) {
            switch (type) {
                case CAPTURE -> captured = captured.add(amount);
                case REFUND -> refunded = refunded.add(amount);
            }
        }
    }

    private static final class Totals {
        final Gross expected = new Gross();
        final Gross actual = new Gross();
        long matched;
        long discrepancies;
    }

    public static List<ReconciliationReport> generate(ReconciliationBatch batch, Comparison comparison, Instant at) {
        var currencies = new TreeMap<String, Totals>();
        // Sum each source occurrence once, independently of the number of findings.
        for (var result : comparison.results()) {
            var b = result.getEntry();
            var c = result.getLedger();
            if (b != null) {
                var totals = currencies.computeIfAbsent(b.getCurrency(), ignored -> new Totals());
                totals.expected.add(b.getType(), b.getAmount());
                if (result.isMatched()) totals.matched++;
            }
            if (c != null) {
                var totals = currencies.computeIfAbsent(c.getCurrency(), ignored -> new Totals());
                totals.actual.add(c.getType(), c.getAmount());
            }
        }
        for (var finding : comparison.discrepancies()) {
            var result = finding.getResult();
            String currency = result.getEntry() == null
                    ? result.getLedger().getCurrency() : result.getEntry().getCurrency();
            currencies.get(currency).discrepancies++;
        }
        return currencies.entrySet().stream().map(entry -> {
            var t = entry.getValue();
            return new ReconciliationReport(batch, entry.getKey(), t.expected.captured, t.expected.refunded,
                    t.actual.captured, t.actual.refunded, t.matched, t.discrepancies, at);
        }).toList();
    }
}
