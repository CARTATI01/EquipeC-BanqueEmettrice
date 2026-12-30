package ma.cartati.issuer.payment.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.issuer.ledger.entity.LedgerEntry;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;
import ma.cartati.issuer.payment.enums.PaymentStatus;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "refunds")
public class Refund {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @Column(name = "payment_transaction_id", nullable = false, updatable = false)
    private UUID paymentTransactionId;
    @Column(name = "refund_id", nullable = false, updatable = false, columnDefinition = "text")
    private String refundId;
    @Column(name = "amount", nullable = false, updatable = false, columnDefinition = "numeric")
    private BigDecimal amount;
    @Column(name = "currency", nullable = false, updatable = false, columnDefinition = "text")
    private String currency;
    @Column(name = "ledger_entry_id", nullable = false, updatable = false)
    private UUID ledgerEntryId;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Refund() {}

    /** LedgerEntryService checks the cumulative refund amount under the source lock. */
    public Refund(PaymentTransaction payment, LedgerEntry credit) {
        if (payment.getStatus() != PaymentStatus.CAPTUREE || credit.getType() != LedgerEntryType.REFUND
                || !payment.getCaptureLedgerEntryId().equals(credit.getOriginalEntryId())
                || !payment.getTransactionId().equals(credit.getTransactionId())
                || !payment.getFundingSourceId().equals(credit.getFundingSourceId())
                || !payment.getCurrency().equals(credit.getCurrency())
                || credit.getAmount().compareTo(payment.getAmount()) > 0
                || credit.getCreatedAt().isBefore(payment.getCapturedAt())) {
            throw new IllegalArgumentException("Refund does not match capture");
        }
        paymentTransactionId = payment.getId();
        ledgerEntryId = Objects.requireNonNull(credit.getId());
        refundId = credit.getOperationId();
        currency = credit.getCurrency();
        amount = credit.getAmount();
        createdAt = credit.getCreatedAt();
    }

    public UUID getId() { return id; }
    public UUID getPaymentTransactionId() { return paymentTransactionId; }
    public String getRefundId() { return refundId; }
    public BigDecimal getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public UUID getLedgerEntryId() { return ledgerEntryId; }
    public Instant getCreatedAt() { return createdAt; }
}
