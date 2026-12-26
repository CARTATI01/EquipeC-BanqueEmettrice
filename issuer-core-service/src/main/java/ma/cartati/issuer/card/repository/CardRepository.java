package ma.cartati.issuer.card.repository;

import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.card.entity.Card;
import org.springframework.data.repository.Repository;

public interface CardRepository extends Repository<Card, UUID> {
    Optional<Card> findById(UUID id);
    Optional<Card> findByCardReference(UUID reference);
}
