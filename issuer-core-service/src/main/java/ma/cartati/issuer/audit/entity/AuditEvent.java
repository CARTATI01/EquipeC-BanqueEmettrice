package ma.cartati.issuer.audit.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.audit.enums.AuditActorRole;
import ma.cartati.issuer.audit.enums.AuditBusinessReason;
import ma.cartati.issuer.audit.enums.AuditOutcome;
import ma.cartati.issuer.audit.enums.AuditReasonCode;
import ma.cartati.issuer.audit.enums.AuditResourceType;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "audit_events")
public class AuditEvent {

    @Id
    private UUID id;

    @Column(nullable = false)
    private UUID actorId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private AuditActorRole actorRole;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private AuditAction action;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private AuditResourceType resourceType;

    @Column(nullable = false)
    private UUID resourceId;

    @Column(length = 128)
    private String transactionId;

    @Enumerated(EnumType.STRING)
    @Column(length = 32)
    private AuditReasonCode reasonCode;

    @Enumerated(EnumType.STRING)
    @Column(length = 32)
    private AuditBusinessReason businessReasonCode;

    @Column(nullable = false)
    private Instant occurredAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private AuditOutcome outcome;

    protected AuditEvent() {
    }

    public AuditEvent(UUID actorId, AuditActorRole actorRole, AuditAction action, AuditResourceType resourceType,
                      UUID resourceId, String transactionId, AuditReasonCode reasonCode,
                      Instant occurredAt, AuditOutcome outcome) {
        this(actorId, actorRole, action, resourceType, resourceId, transactionId, reasonCode, occurredAt, outcome, null);
    }

    public AuditEvent(UUID actorId, AuditActorRole actorRole, AuditAction action, AuditResourceType resourceType,
                      UUID resourceId, String transactionId, AuditReasonCode reasonCode,
                      Instant occurredAt, AuditOutcome outcome, AuditBusinessReason businessReason) {
        this.id = UUID.randomUUID();
        this.actorId = Objects.requireNonNull(actorId, "actorId");
        this.actorRole = Objects.requireNonNull(actorRole, "actorRole");
        this.action = Objects.requireNonNull(action, "action");
        this.resourceType = Objects.requireNonNull(resourceType, "resourceType");
        this.resourceId = Objects.requireNonNull(resourceId, "resourceId");
        this.occurredAt = Objects.requireNonNull(occurredAt, "occurredAt");
        this.outcome = Objects.requireNonNull(outcome, "outcome");

        AuditReasonCode expectedReason = switch (outcome) {
            case SUCCESS -> null;
            case REJECTED -> AuditReasonCode.BUSINESS_RULE_REJECTED;
            case FAILURE -> AuditReasonCode.TECHNICAL_FAILURE;
        };
        if (reasonCode != expectedReason) {
            throw new IllegalArgumentException("Audit reason does not match outcome");
        }
        boolean validBusinessReason = switch (action) {
            case ACCOUNT_BLOCKING -> outcome == AuditOutcome.SUCCESS
                    ? businessReason == AuditBusinessReason.OPERATIONAL_REVIEW
                      || businessReason == AuditBusinessReason.SUSPECTED_ACCOUNT_MISUSE : businessReason == null;
            case ACCOUNT_UNBLOCKING -> outcome == AuditOutcome.SUCCESS
                    ? businessReason == AuditBusinessReason.REVIEW_COMPLETED
                      || businessReason == AuditBusinessReason.ERRONEOUS_BLOCK_CORRECTED : businessReason == null;
            case ACCOUNT_CLOSURE -> outcome == AuditOutcome.SUCCESS
                    ? businessReason == AuditBusinessReason.CUSTOMER_REQUEST
                      || businessReason == AuditBusinessReason.BANK_INITIATIVE : businessReason == null;
            default -> businessReason == null;
        };
        if (!validBusinessReason) {
            throw new IllegalArgumentException("Invalid audit business reason");
        }
        this.businessReasonCode = businessReason;
        AuditResourceType expectedResource = switch (action) {
            case CARD_ISSUANCE, CARD_RECHARGE, CARD_OPPOSITION, CARD_CLOSURE, CARD_REVEAL, CARD_VIEW, CARD_PREPAID_BALANCE_VIEW ->
                    AuditResourceType.CARD;
            case ACCOUNT_LIST_VIEW, CARD_LIST_VIEW -> AuditResourceType.CLIENT;
            case ACCOUNT_OPENING -> outcome == AuditOutcome.SUCCESS
                    ? AuditResourceType.BANK_ACCOUNT : AuditResourceType.CLIENT;
            default -> AuditResourceType.BANK_ACCOUNT;
        };
        if ((action == AuditAction.CARD_ISSUANCE || action == AuditAction.CARD_RECHARGE
                || action == AuditAction.CARD_OPPOSITION || action == AuditAction.CARD_CLOSURE
                || action == AuditAction.CARD_REVEAL)
                && outcome != AuditOutcome.SUCCESS) {
            throw new IllegalArgumentException("Card audit requires a successful outcome");
        }
        if (resourceType != expectedResource) {
            throw new IllegalArgumentException("Audit resource does not match action and outcome");
        }
        if (transactionId != null && (transactionId.isBlank() || transactionId.length() > 128
                || transactionId.codePoints().anyMatch(Character::isISOControl))) {
            throw new IllegalArgumentException("Invalid audit transaction identifier");
        }
        this.transactionId = transactionId;
        this.reasonCode = reasonCode;
    }
}
