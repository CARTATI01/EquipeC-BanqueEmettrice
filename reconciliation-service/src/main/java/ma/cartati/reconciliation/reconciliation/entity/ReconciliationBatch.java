package ma.cartati.reconciliation.reconciliation.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.reconciliation.compensation.entity.CompensationFile;
import ma.cartati.reconciliation.reconciliation.enums.ReconciliationBatchStatus;

@Entity
@Table(name = "reconciliation_batches")
public class ReconciliationBatch {
    @Id
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "file_pk", nullable = false, updatable = false)
    private CompensationFile file;
    @Column(nullable = false, updatable = false)
    private Instant createdAt;
    private Instant startedAt;
    private Instant finishedAt;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ReconciliationBatchStatus status;
    @Version
    private Long version;

    protected ReconciliationBatch() {}

    public ReconciliationBatch(CompensationFile file, Instant createdAt) {
        id = UUID.randomUUID();
        this.file = Objects.requireNonNull(file);
        this.createdAt = Objects.requireNonNull(createdAt);
        status = ReconciliationBatchStatus.PENDING;
    }

    public void start(Instant time) {
        if (status != ReconciliationBatchStatus.PENDING || Objects.requireNonNull(time).isBefore(createdAt)) {
            throw new IllegalStateException("Batch cannot start");
        }
        startedAt = time;
        status = ReconciliationBatchStatus.RUNNING;
    }

    public void complete(Instant time) { finish(time, ReconciliationBatchStatus.COMPLETED); }
    public void fail(Instant time) { finish(time, ReconciliationBatchStatus.FAILED); }

    private void finish(Instant time, ReconciliationBatchStatus outcome) {
        if (status != ReconciliationBatchStatus.RUNNING || Objects.requireNonNull(time).isBefore(startedAt)) {
            throw new IllegalStateException("Batch cannot finish");
        }
        finishedAt = time;
        status = outcome;
    }

    public UUID getId() { return id; }
    public CompensationFile getFile() { return file; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getFinishedAt() { return finishedAt; }
    public ReconciliationBatchStatus getStatus() { return status; }
}
