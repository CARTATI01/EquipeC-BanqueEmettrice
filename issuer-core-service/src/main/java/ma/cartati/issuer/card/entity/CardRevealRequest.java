package ma.cartati.issuer.card.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "card_reveal_requests")
public class CardRevealRequest {
    @Id
    private UUID id;
    @Column(nullable = false, updatable = false)
    private UUID cardId;
    @Column(nullable = false, updatable = false)
    private UUID clientId;
    @Column(nullable = false, updatable = false)
    private Instant expiresAt;
    private Instant consumedAt;

    protected CardRevealRequest() {}

    public CardRevealRequest(UUID cardId, UUID clientId, Instant now) {
        this.id = UUID.randomUUID();
        this.cardId = cardId;
        this.clientId = clientId;
        this.expiresAt = now.plusSeconds(120);
    }

    public UUID getId() { return id; }
    public Instant getExpiresAt() { return expiresAt; }
}
