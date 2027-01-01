package ma.cartati.reconciliation.reconciliation.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.reconciliation.compensation.entity.CompensationEntry;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "reconciliation_results")
public class ReconciliationResult {
    @Id @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "batch_id")
    private ReconciliationBatch batch;
    @Column(nullable = false)
    private UUID filePk;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "entry_id")
    private CompensationEntry entry;
    @Embedded
    private LedgerSnapshot ledger;
    @Column(nullable = false)
    private boolean matched;
    @Column(nullable = false)
    private Instant recordedAt;

    protected ReconciliationResult() {}

    public ReconciliationResult(ReconciliationBatch batch, CompensationEntry entry, LedgerSnapshot ledger,
                                boolean matched, Instant recordedAt) {
        this.batch = Objects.requireNonNull(batch);
        this.filePk = batch.getFile().getId();
        if (entry == null && ledger == null) throw new IllegalArgumentException("Missing both sources");
        if (entry != null && !filePk.equals(entry.getFile().getId())) {
            throw new IllegalArgumentException("Entry outside batch file");
        }
        if (matched && (entry == null || ledger == null
                || !entry.getOperationId().equals(ledger.getOperationId())
                || !entry.getTransactionId().equals(ledger.getTransactionId())
                || entry.getType() != ledger.getType()
                || !entry.getCurrency().equals(ledger.getCurrency())
                || entry.getAmount().compareTo(ledger.getAmount()) != 0)) {
            throw new IllegalArgumentException("Inconsistent matched result");
        }
        this.entry = entry;
        this.ledger = ledger;
        this.matched = matched;
        this.recordedAt = Objects.requireNonNull(recordedAt);
    }

    public UUID getId() { return id; }
    public ReconciliationBatch getBatch() { return batch; }
    public CompensationEntry getEntry() { return entry; }
    public LedgerSnapshot getLedger() { return ledger; }
    public boolean isMatched() { return matched; }
    public Instant getRecordedAt() { return recordedAt; }
}
