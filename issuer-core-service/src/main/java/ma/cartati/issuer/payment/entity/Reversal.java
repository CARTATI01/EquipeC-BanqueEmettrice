package ma.cartati.issuer.payment.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.issuer.payment.enums.PaymentDecisionReason;
import ma.cartati.issuer.payment.enums.PaymentStatus;
import ma.cartati.issuer.payment.enums.ReservationStatus;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "reversals")
public class Reversal {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @Column(name = "transaction_id", nullable = false, updatable = false, columnDefinition = "text")
    private String transactionId;
    @Column(name = "payment_transaction_id", updatable = false)
    private UUID paymentTransactionId;
    @Column(name = "fund_reservation_id", updatable = false)
    private UUID fundReservationId;
    @Column(name = "operation_id", nullable = false, updatable = false, columnDefinition = "text")
    private String operationId;
    @Enumerated(EnumType.STRING)
    @Column(name = "reason", nullable = false, updatable = false, length = 32)
    private PaymentDecisionReason reason;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Reversal() {}

    /** A reversal can precede the payment. In that case only the external reference is known. */
    public static Reversal early(String transactionId, String operationId, PaymentDecisionReason reason, Instant time) {
        return new Reversal(transactionId, operationId, reason, time);
    }

    private Reversal(String transactionId, String operationId, PaymentDecisionReason reason, Instant time) {
        if (transactionId == null || transactionId.isBlank() || transactionId.codePoints().anyMatch(Character::isISOControl)
                || operationId == null || operationId.isBlank() || operationId.codePoints().anyMatch(Character::isISOControl)
                || reason == null || !reason.isCancellation()) {
            throw new IllegalArgumentException("Invalid reversal");
        }
        this.transactionId = transactionId;
        this.operationId = operationId;
        this.reason = reason;
        createdAt = Objects.requireNonNull(time);
    }

    public Reversal(PaymentTransaction payment, FundReservation reservation, String operationId) {
        this(payment.getTransactionId(), operationId, payment.getDecisionReason(), payment.getCancelledAt());
        if (payment.getStatus() != PaymentStatus.ANNULEE
                || (payment.getAuthorizedAt() != null) != (reservation != null)) {
            throw new IllegalStateException("Invalid cancellation state");
        }
        paymentTransactionId = payment.getId();
        if (reservation != null) {
            if (!paymentTransactionId.equals(reservation.getPaymentTransactionId())
                    || reservation.getStatus() != ReservationStatus.RELEASED) {
                throw new IllegalArgumentException("Expected released reservation");
            }
            fundReservationId = Objects.requireNonNull(reservation.getId());
        }
    }

    public UUID getId() { return id; }
    public String getTransactionId() { return transactionId; }
    public UUID getPaymentTransactionId() { return paymentTransactionId; }
    public UUID getFundReservationId() { return fundReservationId; }
    public String getOperationId() { return operationId; }
    public PaymentDecisionReason getReason() { return reason; }
    public Instant getCreatedAt() { return createdAt; }
}
