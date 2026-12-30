package ma.cartati.issuer.payment.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.time.temporal.ChronoUnit;
import ma.cartati.issuer.payment.enums.OtpChallengeStatus;
import ma.cartati.issuer.payment.enums.PaymentDecisionReason;

@Entity
@Table(name = "otp_challenges")
public class OtpChallenge {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @Column(name = "payment_transaction_id", nullable = false, updatable = false)
    private UUID paymentTransactionId;
    @Column(name = "verifier", nullable = false, updatable = false)
    private byte[] verifier;
    @Column(name = "key_version", nullable = false, updatable = false, columnDefinition = "text")
    private String keyVersion;
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private OtpChallengeStatus status;
    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;
    @Column(name = "max_attempts", nullable = false, updatable = false)
    private int maxAttempts;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;
    @Column(name = "verified_at")
    private Instant verifiedAt;
    @Version
    @Column(nullable = false)
    private Long version;

    protected OtpChallenge() {}

    /** Only an opaque, keyed verifier may be supplied by the verification layer. */
    public OtpChallenge(PaymentTransaction payment, byte[] verifier, String keyVersion,
                        int maxAttempts, Instant createdAt, Instant expiresAt) {
        if (!payment.isPending() || payment.getDecisionReason() != PaymentDecisionReason.OTP_REQUIRED) {
            throw new IllegalStateException("Payment does not require confirmation");
        }
        this.createdAt = createdAt.truncatedTo(ChronoUnit.MICROS);
        this.expiresAt = expiresAt.truncatedTo(ChronoUnit.MICROS);
        if (this.createdAt.isBefore(payment.getCreatedAt()) || !this.expiresAt.isAfter(this.createdAt)
                || maxAttempts < 1 || verifier == null || verifier.length < 32 || keyVersion == null || keyVersion.isBlank()) {
            throw new IllegalArgumentException("Invalid challenge metadata");
        }
        paymentTransactionId = Objects.requireNonNull(payment.getId());
        this.verifier = verifier.clone();
        this.keyVersion = keyVersion;
        this.maxAttempts = maxAttempts;
        status = OtpChallengeStatus.PENDING;
    }

    private boolean matchesVerifier(byte[] candidate) {
        return java.security.MessageDigest.isEqual(verifier, candidate);
    }

    public void recordAttempt(PaymentTransaction payment, byte[] candidate, Instant now) {
        if (status != OtpChallengeStatus.PENDING || !paymentTransactionId.equals(payment.getId())
                || !payment.isPending() || payment.getDecisionReason() != PaymentDecisionReason.OTP_REQUIRED) {
            throw new IllegalStateException("Challenge unavailable");
        }
        if (now.isBefore(createdAt)) {
            throw new IllegalArgumentException("Invalid attempt time");
        }
        if (!now.isBefore(expiresAt)) {
            status = OtpChallengeStatus.EXPIRED;
            return;
        }
        attemptCount++;
        if (matchesVerifier(candidate)) {
            verifiedAt = now.truncatedTo(ChronoUnit.MICROS);
            status = OtpChallengeStatus.VERIFIED;
        } else if (attemptCount == maxAttempts) {
            status = OtpChallengeStatus.EXHAUSTED;
        }
    }

    public void invalidate() {
        if (status == OtpChallengeStatus.PENDING) {
            status = OtpChallengeStatus.INVALIDATED;
        }
    }

    public UUID getId() { return id; }
    public UUID getPaymentTransactionId() { return paymentTransactionId; }
    public String getKeyVersion() { return keyVersion; }
    public OtpChallengeStatus getStatus() { return status; }
    public int getAttemptCount() { return attemptCount; }
    public int getMaxAttempts() { return maxAttempts; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getVerifiedAt() { return verifiedAt; }
    public Long getVersion() { return version; }
}
