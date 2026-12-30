package ma.cartati.issuer.payment.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.issuer.payment.enums.ReservationStatus;

@Entity
@Table(name = "fund_reservations")
public class FundReservation {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @Column(name = "payment_transaction_id", nullable = false, updatable = false)
    private UUID paymentTransactionId;
    @Column(name = "funding_source_id", nullable = false, updatable = false)
    private UUID fundingSourceId;
    @Column(name = "amount", nullable = false, updatable = false, columnDefinition = "numeric")
    private BigDecimal amount;
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private ReservationStatus status;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "expires_at", updatable = false)
    private Instant expiresAt;
    @Column(name = "captured_at")
    private Instant capturedAt;
    @Column(name = "released_at")
    private Instant releasedAt;
    @Version
    @Column(nullable = false)
    private Long version;

    protected FundReservation() {}

    /** Individual commitment only. FundingSource owns the balance under its root lock. */
    public FundReservation(PaymentTransaction payment, Instant expiresAt) {
        if (!payment.isAuthorized()) {
            throw new IllegalStateException("Reservation requires an authorized payment");
        }
        paymentTransactionId = Objects.requireNonNull(payment.getId());
        fundingSourceId = Objects.requireNonNull(payment.getFundingSourceId());
        amount = payment.getAmount();
        createdAt = payment.getAuthorizedAt();
        this.expiresAt = expiresAt == null ? null : expiresAt.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        if (this.expiresAt != null && !this.expiresAt.isAfter(createdAt)) {
            throw new IllegalArgumentException("Invalid reservation expiry");
        }
        status = ReservationStatus.ACTIVE;
    }

    public void settle(PaymentTransaction payment) {
        if (status != ReservationStatus.ACTIVE || !paymentTransactionId.equals(payment.getId())) {
            throw new IllegalStateException("Reservation cannot be settled");
        }
        switch (payment.getStatus()) {
            case CAPTUREE -> {
                capturedAt = payment.getCapturedAt();
                status = ReservationStatus.CAPTURED;
            }
            case ANNULEE -> {
                releasedAt = payment.getCancelledAt();
                status = ReservationStatus.RELEASED;
            }
            default -> throw new IllegalStateException("Payment is not captured or cancelled");
        }
    }

    public UUID getId() { return id; }
    public UUID getPaymentTransactionId() { return paymentTransactionId; }
    public UUID getFundingSourceId() { return fundingSourceId; }
    public BigDecimal getAmount() { return amount; }
    public ReservationStatus getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getCapturedAt() { return capturedAt; }
    public Instant getReleasedAt() { return releasedAt; }
    public Long getVersion() { return version; }
}
