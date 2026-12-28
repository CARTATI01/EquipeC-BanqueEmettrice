package ma.cartati.issuer.card.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.audit.enums.AuditActorRole;
import ma.cartati.issuer.card.enums.CardOppositionReason;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "card_oppositions")
public class CardOpposition {
    @Id
    private UUID cardId;
    @Column(nullable = false, updatable = false)
    private UUID actorId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    private AuditActorRole actorRole;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 24)
    private CardOppositionReason reason;
    @Column(nullable = false, updatable = false)
    private Instant occurredAt;

    protected CardOpposition() {}

    public CardOpposition(UUID cardId, UUID actorId, AuditActorRole actorRole, CardOppositionReason reason, Instant occurredAt) {
        this.cardId = cardId;
        this.actorId = actorId;
        this.actorRole = actorRole;
        this.reason = reason;
        this.occurredAt = occurredAt;
    }
}
