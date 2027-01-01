package ma.cartati.issuer.ledger.service;

import java.time.Instant;
import java.util.List;
import ma.cartati.issuer.ledger.dto.response.ReconciliationLedgerEntry;
import ma.cartati.issuer.ledger.dto.response.ReconciliationLedgerEntry.Status;
import ma.cartati.issuer.ledger.repository.LedgerEntryRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InternalLedgerReadService {
    private final LedgerEntryRepository entries;

    public InternalLedgerReadService(LedgerEntryRepository entries) {
        this.entries = entries;
    }

    @Transactional(readOnly = true)
    public List<ReconciliationLedgerEntry> read(Instant from, Instant to) {
        return entries.reconciliationEntries(from, to).stream().map(row -> {
            var entry = row.entry();
            return new ReconciliationLedgerEntry(entry.getOperationId(), entry.getTransactionId(), entry.getType(),
                    entry.getDirection(), entry.getAmount().movePointRight(2).longValueExact(), entry.getCurrency(),
                    entry.getCreatedAt(), entry.getFundingSourceId(),
                    row.fullyRefunded() ? Status.REMBOURSEE : Status.CAPTUREE);
        }).toList();
    }
}
