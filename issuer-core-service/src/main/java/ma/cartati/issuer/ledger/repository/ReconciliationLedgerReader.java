package ma.cartati.issuer.ledger.repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import ma.cartati.issuer.ledger.dto.ReconciliationLedgerEntry;
import ma.cartati.issuer.ledger.dto.ReconciliationLedgerEntry.TransactionStatus;
import ma.cartati.issuer.ledger.enums.LedgerDirection;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ReconciliationLedgerReader {
    private final JdbcTemplate jdbc;

    public ReconciliationLedgerReader(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // One statement gives a consistent view of the selected day and all refunds of each capture.
    @Transactional(readOnly = true)
    public List<ReconciliationLedgerEntry> read(Instant start, Instant end) {
        if (!start.isBefore(end)) throw new IllegalArgumentException("Invalid ledger interval");
        return jdbc.query("""
                SELECT e.operation_id, e.transaction_id, e.funding_source_id, e.entry_type,
                       e.direction, e.amount, e.currency, e.created_at, c.amount AS captured,
                       COALESCE((SELECT SUM(r.amount) FROM ledger_entries r
                                 WHERE r.original_entry_id = c.id AND r.entry_type = 'REFUND'), 0) AS refunded
                FROM ledger_entries e
                LEFT JOIN ledger_entries c ON c.id = COALESCE(e.original_entry_id, e.id)
                    AND c.entry_type = 'CAPTURE' AND c.transaction_id = e.transaction_id
                    AND c.funding_source_id = e.funding_source_id AND c.currency = e.currency
                WHERE e.entry_type IN ('CAPTURE','REFUND') AND e.created_at >= ? AND e.created_at < ?
                ORDER BY e.created_at, e.id
                """, (row, index) -> {
            var captured = row.getBigDecimal("captured");
            var refunded = row.getBigDecimal("refunded");
            if (captured == null || refunded.compareTo(captured) > 0) {
                throw new IllegalStateException("Inconsistent financial history");
            }
            return new ReconciliationLedgerEntry(row.getString("operation_id"),
                    LedgerEntryType.valueOf(row.getString("entry_type")),
                    LedgerDirection.valueOf(row.getString("direction")),
                    row.getBigDecimal("amount").movePointRight(2).longValueExact(),
                    row.getString("currency"), row.getObject("created_at", OffsetDateTime.class).toInstant(),
                    row.getString("transaction_id"), row.getObject("funding_source_id", UUID.class),
                    refunded.compareTo(captured) == 0 ? TransactionStatus.REMBOURSEE : TransactionStatus.CAPTUREE);
        }, start.atOffset(ZoneOffset.UTC), end.atOffset(ZoneOffset.UTC));
    }
}
