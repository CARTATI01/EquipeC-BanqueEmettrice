package ma.cartati.reconciliation.discrepancy.mapper;

import ma.cartati.reconciliation.discrepancy.dto.DiscrepancyResponse;
import ma.cartati.reconciliation.discrepancy.entity.Discrepancy;

public final class DiscrepancyMapper {
    private DiscrepancyMapper() {}

    public static DiscrepancyResponse response(Discrepancy discrepancy) {
        var result = discrepancy.getResult();
        var b = result.getEntry();
        var c = result.getLedger();
        Long expected = b == null ? null : b.getAmount().movePointRight(2).longValueExact();
        Long actual = c == null ? null : c.getAmount().movePointRight(2).longValueExact();
        boolean paired = b != null && c != null;
        boolean sameCurrency = paired && b.getCurrency().equals(c.getCurrency());
        String currency = b == null ? c.getCurrency() : c == null || sameCurrency ? b.getCurrency() : null;
        String transaction = b == null ? c.getTransactionId() : b.getTransactionId();
        if (paired && !transaction.equals(c.getTransactionId())) transaction = null;
        return new DiscrepancyResponse(discrepancy.getId(), b == null ? c.getOperationId() : b.getOperationId(),
                discrepancy.getType(), expected, actual, discrepancy.getStatus(), transaction, currency,
                sameCurrency ? actual - expected : null);
    }
}
