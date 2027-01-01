package ma.cartati.reconciliation.discrepancy.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.reconciliation.discrepancy.enums.DiscrepancyStatus;
import ma.cartati.reconciliation.discrepancy.enums.DiscrepancyType;
import ma.cartati.reconciliation.reconciliation.entity.ReconciliationResult;
import org.hibernate.annotations.DynamicUpdate;

@Entity
@DynamicUpdate
@Table(name = "reconciliation_discrepancies")
public class Discrepancy {
    @Id @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "result_id")
    private ReconciliationResult result;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private DiscrepancyType type;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private DiscrepancyStatus status;
    @Column(nullable = false)
    private Instant detectedAt;

    protected Discrepancy() {}

    public Discrepancy(ReconciliationResult result, DiscrepancyType type, Instant detectedAt) {
        if (result.isMatched()) throw new IllegalArgumentException("Matched result cannot have discrepancies");
        this.result = result;
        this.type = Objects.requireNonNull(type);
        this.status = DiscrepancyStatus.DETECTED;
        this.detectedAt = Objects.requireNonNull(detectedAt);
    }

    public void resolve() {
        if (status != DiscrepancyStatus.DETECTED) throw new IllegalStateException("Invalid discrepancy transition");
        status = DiscrepancyStatus.RESOLVED;
    }

    public UUID getId() { return id; }
    public ReconciliationResult getResult() { return result; }
    public DiscrepancyType getType() { return type; }
    public DiscrepancyStatus getStatus() { return status; }
    public Instant getDetectedAt() { return detectedAt; }
}
