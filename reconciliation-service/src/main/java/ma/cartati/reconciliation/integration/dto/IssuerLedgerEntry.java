package ma.cartati.reconciliation.integration.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.Instant;
import ma.cartati.reconciliation.compensation.enums.CompensationEntryType;
import ma.cartati.reconciliation.reconciliation.entity.LedgerSnapshot;

/** Validate the wire types before Jackson can coerce strings or decimal numbers. */
public record IssuerLedgerEntry(String operationId, String transactionId, String fundingSourceId,
        CompensationEntryType type, LedgerSnapshot.Direction direction, LedgerSnapshot.TransactionStatus status,
        long amount, String currency, Instant createdAt) {

    public static IssuerLedgerEntry parse(JsonNode row) {
        var cents = row.path("amount");
        if (!cents.isIntegralNumber() || !cents.canConvertToLong() || cents.longValue() < 0) {
            throw new IllegalArgumentException("Invalid ledger amount");
        }
        String time = text(row, "createdAt");
        if (!time.endsWith("Z") && !time.endsWith("+00:00")) {
            throw new IllegalArgumentException("UTC timestamp required");
        }
        return new IssuerLedgerEntry(text(row, "operationId"), text(row, "transactionId"),
                text(row, "fundingSourceId"), CompensationEntryType.valueOf(text(row, "type")),
                LedgerSnapshot.Direction.valueOf(text(row, "direction")),
                LedgerSnapshot.TransactionStatus.valueOf(text(row, "transactionStatus")),
                cents.longValue(), text(row, "currency"), Instant.parse(time));
    }

    private static String text(JsonNode row, String field) {
        var value = row.path(field);
        if (!value.isTextual() || value.textValue().isBlank()) {
            throw new IllegalArgumentException("Missing or invalid ledger field");
        }
        return value.textValue();
    }

    public LedgerSnapshot snapshot() {
        return new LedgerSnapshot(fundingSourceId, operationId, transactionId, type, direction, status,
                BigDecimal.valueOf(amount, 2), currency, createdAt);
    }
}
