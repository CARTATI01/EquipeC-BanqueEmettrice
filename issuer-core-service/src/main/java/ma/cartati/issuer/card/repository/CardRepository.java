package ma.cartati.issuer.card.repository;

import java.util.Optional;
import java.util.List;
import java.util.UUID;
import java.time.Instant;
import java.time.LocalDate;
import ma.cartati.issuer.card.entity.Card;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface CardRepository extends Repository<Card, UUID> {
    Optional<Card> findById(UUID id);
    Optional<Card> findByCardReference(UUID reference);
    Optional<Card> findByIdAndHolderId(UUID id, UUID holderId);
    List<Card> findByHolderIdOrderByIssuedAtDescIdAsc(UUID holderId);

    @Query("select card.prepaidBalanceId from PrepaidCard card where card.id = :id")
    Optional<UUID> findPrepaidSourceId(UUID id);

    @Query(value = """
            SELECT COALESCE(account_id, prepaid_balance_id) FROM cards
            WHERE id = :id AND (CAST(:holder AS UUID) IS NULL OR holder_id = :holder)
            """, nativeQuery = true)
    Optional<UUID> findSourceId(UUID id, UUID holder);

    @Query(value = """
            SELECT EXISTS (
                SELECT 1 FROM cards
                WHERE account_id = :account AND status = 'ACTIVE'
                  AND ((card_type = 'CLASSIC' AND expiration_date >= :today)
                    OR (card_type = 'VIRTUAL' AND expires_at > :now))
            )
            """, nativeQuery = true)
    boolean hasUsableOrReactivableCards(UUID account, LocalDate today, Instant now);
}
