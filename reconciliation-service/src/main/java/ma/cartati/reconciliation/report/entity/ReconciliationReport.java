package ma.cartati.reconciliation.report.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.reconciliation.reconciliation.entity.ReconciliationBatch;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "reconciliation_reports")
public class ReconciliationReport {
    @Id @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "batch_id")
    private ReconciliationBatch batch;
    @Column(nullable = false, length = 3)
    private String currency;
    @Column(nullable = false, precision = 38, scale = 0)
    private BigDecimal capturedExpectedCents;
    @Column(nullable = false, precision = 38, scale = 0)
    private BigDecimal refundedExpectedCents;
    @Column(nullable = false, precision = 38, scale = 0)
    private BigDecimal capturedActualCents;
    @Column(nullable = false, precision = 38, scale = 0)
    private BigDecimal refundedActualCents;
    @Column(nullable = false)
    private long matchedCount;
    @Column(nullable = false)
    private long discrepancyCount;
    @Column(nullable = false)
    private Instant recordedAt;

    protected ReconciliationReport() {}

    public ReconciliationReport(ReconciliationBatch batch, String currency,
                                BigDecimal capturedExpected, BigDecimal refundedExpected,
                                BigDecimal capturedActual, BigDecimal refundedActual,
                                long matchedCount, long discrepancyCount, Instant recordedAt) {
        this.batch = Objects.requireNonNull(batch);
        if (currency == null || currency.isBlank() || currency.length() != 3
                || matchedCount < 0 || discrepancyCount < 0) {
            throw new IllegalArgumentException("Invalid currency or count");
        }
        this.currency = currency;
        this.capturedExpectedCents = cents(capturedExpected);
        this.refundedExpectedCents = cents(refundedExpected);
        this.capturedActualCents = cents(capturedActual);
        this.refundedActualCents = cents(refundedActual);
        this.matchedCount = matchedCount;
        this.discrepancyCount = discrepancyCount;
        this.recordedAt = Objects.requireNonNull(recordedAt);
    }

    private static BigDecimal cents(BigDecimal amount) {
        var value = amount.movePointRight(2).setScale(0, java.math.RoundingMode.UNNECESSARY);
        if (value.signum() < 0 || value.precision() > 38) throw new IllegalArgumentException("Invalid gross total");
        return value;
    }

    public UUID getId() { return id; }
    public ReconciliationBatch getBatch() { return batch; }
    public String getCurrency() { return currency; }
    public long getMatchedCount() { return matchedCount; }
    public long getDiscrepancyCount() { return discrepancyCount; }
    public Instant getRecordedAt() { return recordedAt; }
    public BigDecimal getCapturedExpected() { return capturedExpectedCents.movePointLeft(2); }
    public BigDecimal getRefundedExpected() { return refundedExpectedCents.movePointLeft(2); }
    public BigDecimal getCapturedActual() { return capturedActualCents.movePointLeft(2); }
    public BigDecimal getRefundedActual() { return refundedActualCents.movePointLeft(2); }
    public BigDecimal getTotalExpected() { return getCapturedExpected().subtract(getRefundedExpected()); }
    public BigDecimal getTotalActual() { return getCapturedActual().subtract(getRefundedActual()); }
    public BigDecimal getTotalDifference() { return getTotalActual().subtract(getTotalExpected()); }
}
