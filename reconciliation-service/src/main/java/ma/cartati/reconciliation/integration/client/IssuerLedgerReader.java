package ma.cartati.reconciliation.integration.client;

import java.time.LocalDate;
import java.util.List;
import ma.cartati.reconciliation.integration.dto.IssuerLedgerEntry;

public interface IssuerLedgerReader {
    List<IssuerLedgerEntry> read(LocalDate businessDate, String correlationId, String traceparent);

    final class Unavailable extends RuntimeException {
        public Unavailable() { super("Issuer ledger unavailable"); }
    }
}
