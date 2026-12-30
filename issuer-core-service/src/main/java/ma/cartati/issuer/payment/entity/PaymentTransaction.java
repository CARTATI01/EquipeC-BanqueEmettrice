package ma.cartati.issuer.payment.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.issuer.card.entity.Card;
import ma.cartati.issuer.ledger.entity.LedgerEntry;
import ma.cartati.issuer.ledger.enums.LedgerDirection;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;
import ma.cartati.issuer.payment.enums.PaymentChannel;
import ma.cartati.issuer.payment.enums.PaymentDecisionReason;
import ma.cartati.issuer.payment.enums.PaymentStatus;

@Entity
@Table(name = "payment_transactions")
public class PaymentTransaction {
    private static final BigDecimal MAX_AMOUNT = BigDecimal.valueOf(Long.MAX_VALUE, 2);

    @Id
    private UUID id;
    @Column(name = "transaction_id", nullable = false, updatable = false, columnDefinition = "text")
    private String transactionId;
    @Column(name = "card_id")
    private UUID cardId;
    @Column(name = "funding_source_id")
    private UUID fundingSourceId;
    @Column(nullable = false, updatable = false, columnDefinition = "numeric")
    private BigDecimal amount;
    @Column(nullable = false, updatable = false, length = 3)
    private String currency;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, columnDefinition = "text")
    private PaymentChannel channel;
    @Column(name = "merchant_id", nullable = false, updatable = false, columnDefinition = "text")
    private String merchantId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private PaymentStatus status = PaymentStatus.EN_ATTENTE;
    @Enumerated(EnumType.STRING)
    @Column(name = "decision_reason", columnDefinition = "text")
    private PaymentDecisionReason decisionReason;
    @Column(name = "authorization_code", columnDefinition = "text")
    private String authorizationCode;
    @Column(name = "capture_ledger_entry_id")
    private UUID captureLedgerEntryId;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "authorized_at")
    private Instant authorizedAt;
    @Column(name = "captured_at")
    private Instant capturedAt;
    @Column(name = "cancelled_at")
    private Instant cancelledAt;
    @Version
    @Column(nullable = false)
    private Long version;

    protected PaymentTransaction() {}

    public PaymentTransaction(String transactionId, BigDecimal amount, String currency, PaymentChannel channel,
                              String merchantId, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.transactionId = reference(transactionId);
        this.amount = exactAmount(amount);
        if (!"MAD".equals(currency)) {
            throw new IllegalArgumentException("Unsupported payment currency");
        }
        this.currency = currency;
        this.channel = Objects.requireNonNull(channel, "channel");
        this.merchantId = reference(merchantId);
        this.createdAt = timestamp(createdAt);
    }

    public void associateCard(Card card) {
        requireStatus(PaymentStatus.EN_ATTENTE);
        if (cardId != null) {
            throw new IllegalStateException("Payment instrument already associated");
        }
        UUID instrument = Objects.requireNonNull(card.getId(), "card id");
        UUID source = Objects.requireNonNull(card.getFundingSourceId(), "funding source id");
        cardId = instrument;
        fundingSourceId = source;
    }

    public void requireOtp() {
        requireStatus(PaymentStatus.EN_ATTENTE);
        decisionReason = PaymentDecisionReason.OTP_REQUIRED;
    }

    /** The caller reserves funds under the source lock in the same transaction. */
    public void authorize(String code, Instant time) {
        requireStatus(PaymentStatus.EN_ATTENTE);
        if (cardId == null || fundingSourceId == null) {
            throw new IllegalStateException("Payment instrument required");
        }
        Instant decision = atOrAfter(time, createdAt);
        authorizationCode = code == null ? null : reference(code);
        decisionReason = null;
        authorizedAt = decision;
        status = PaymentStatus.AUTORISEE;
    }

    public void refuse(PaymentDecisionReason reason) {
        requireStatus(PaymentStatus.EN_ATTENTE);
        if (reason == null || !reason.isRefusal()) {
            throw new IllegalArgumentException("Expected a refusal reason");
        }
        decisionReason = reason;
        status = PaymentStatus.REFUSEE;
    }

    public void markCaptured(LedgerEntry capture) {
        requireStatus(PaymentStatus.AUTORISEE);
        if (capture.getType() != LedgerEntryType.CAPTURE || capture.getDirection() != LedgerDirection.DEBIT
                || !fundingSourceId.equals(capture.getFundingSourceId())
                || !transactionId.equals(capture.getTransactionId())
                || !currency.equals(capture.getCurrency()) || amount.compareTo(capture.getAmount()) != 0) {
            throw new IllegalArgumentException("Capture does not match payment");
        }
        Instant time = atOrAfter(capture.getCreatedAt(), authorizedAt);
        captureLedgerEntryId = Objects.requireNonNull(capture.getId(), "capture id");
        capturedAt = time;
        status = PaymentStatus.CAPTUREE;
    }

    public void markCancelled(PaymentDecisionReason reason, Instant time) {
        if (!isPending() && !isAuthorized()) {
            throw new IllegalStateException("Payment cannot be cancelled");
        }
        if (reason == null || !reason.isCancellation()) {
            throw new IllegalArgumentException("Expected a cancellation reason");
        }
        cancelledAt = atOrAfter(time, isPending() ? createdAt : authorizedAt);
        decisionReason = reason;
        status = PaymentStatus.ANNULEE;
    }

    /** Total supplied by the caller from definitive ledger entries under the source lock. */
    public void markFullyRefunded(BigDecimal refundedAmount) {
        requireStatus(PaymentStatus.CAPTUREE);
        if (amount.compareTo(exactAmount(refundedAmount)) != 0) {
            throw new IllegalArgumentException("Payment is not fully refunded");
        }
        status = PaymentStatus.REMBOURSEE;
    }

    private void requireStatus(PaymentStatus expected) {
        if (status != expected) {
            throw new IllegalStateException("Invalid payment status transition");
        }
    }

    private static BigDecimal exactAmount(BigDecimal value) {
        if (value == null || value.signum() <= 0 || value.compareTo(MAX_AMOUNT) > 0) {
            throw new IllegalArgumentException("Invalid payment amount");
        }
        try {
            return value.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException failure) {
            throw new IllegalArgumentException("Payment requires whole cents", failure);
        }
    }

    private static String reference(String value) {
        if (value == null || value.isBlank() || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid payment reference");
        }
        return value;
    }

    private static Instant timestamp(Instant time) {
        return Objects.requireNonNull(time, "timestamp").truncatedTo(ChronoUnit.MICROS);
    }

    private static Instant atOrAfter(Instant time, Instant previous) {
        Instant result = timestamp(time);
        if (result.isBefore(previous)) {
            throw new IllegalArgumentException("Invalid payment chronology");
        }
        return result;
    }

    public boolean isPending() { return status == PaymentStatus.EN_ATTENTE; }
    public boolean isAuthorized() { return status == PaymentStatus.AUTORISEE; }
    public UUID getId() { return id; }
    public String getTransactionId() { return transactionId; }
    public UUID getCardId() { return cardId; }
    public UUID getFundingSourceId() { return fundingSourceId; }
    public BigDecimal getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public PaymentChannel getChannel() { return channel; }
    public String getMerchantId() { return merchantId; }
    public PaymentStatus getStatus() { return status; }
    public PaymentDecisionReason getDecisionReason() { return decisionReason; }
    public String getAuthorizationCode() { return authorizationCode; }
    public UUID getCaptureLedgerEntryId() { return captureLedgerEntryId; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getAuthorizedAt() { return authorizedAt; }
    public Instant getCapturedAt() { return capturedAt; }
    public Instant getCancelledAt() { return cancelledAt; }
    public Long getVersion() { return version; }
}
