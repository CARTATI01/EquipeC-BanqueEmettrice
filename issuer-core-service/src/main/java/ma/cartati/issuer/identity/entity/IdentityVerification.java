package ma.cartati.issuer.identity.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.issuer.identity.enums.IdentityStatus;

@Entity
@Table(name = "identity_verifications")
public class IdentityVerification {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "client_id", nullable = false, unique = true, updatable = false)
    private UUID clientId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private IdentityStatus status = IdentityStatus.UNVERIFIED;

    @Column(name = "verified_by")
    private UUID verifiedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Version
    @Column(nullable = false)
    private Long version;

    protected IdentityVerification() {
    }

    public IdentityVerification(UUID clientId) {
        this.clientId = Objects.requireNonNull(clientId, "clientId");
    }

    public void approve(UUID agentId, Instant decisionTime) {
        if (status != IdentityStatus.UNVERIFIED && status != IdentityStatus.REJECTED) {
            throw new IllegalStateException("Cannot approve identity verification from " + status);
        }
        recordDecision(IdentityStatus.VERIFIED, agentId, decisionTime);
    }

    public void reject(UUID agentId, Instant decisionTime) {
        if (status != IdentityStatus.UNVERIFIED) {
            throw new IllegalStateException("Cannot reject identity verification from " + status);
        }
        recordDecision(IdentityStatus.REJECTED, agentId, decisionTime);
    }

    private void recordDecision(IdentityStatus decision, UUID agentId, Instant decisionTime) {
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(decisionTime, "decisionTime");
        verifiedBy = agentId;
        decidedAt = decisionTime;
        status = decision;
    }

    public boolean isVerified() {
        return status == IdentityStatus.VERIFIED;
    }

    public UUID getId() {
        return id;
    }

    public UUID getClientId() {
        return clientId;
    }

    public IdentityStatus getStatus() {
        return status;
    }

    public UUID getVerifiedBy() {
        return verifiedBy;
    }

    public Instant getDecidedAt() {
        return decidedAt;
    }

    public Long getVersion() {
        return version;
    }
}
