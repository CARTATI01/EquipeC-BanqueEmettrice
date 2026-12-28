package ma.cartati.issuer.card.repository;

import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.card.entity.CardRevealRequest;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface CardRevealRequestRepository extends Repository<CardRevealRequest, UUID> {
    CardRevealRequest save(CardRevealRequest request);

    boolean existsByIdAndCardIdAndClientIdAndConsumedAtIsNullAndExpiresAtAfter(
            UUID id, UUID cardId, UUID clientId, Instant now);

    @Modifying
    @Query("""
            update CardRevealRequest r set r.consumedAt = :now
            where r.id = :id and r.cardId = :card and r.clientId = :client
              and r.consumedAt is null and r.expiresAt > :now
            """)
    int consume(UUID id, UUID card, UUID client, Instant now);
}
