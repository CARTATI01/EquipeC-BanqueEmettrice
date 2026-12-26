package ma.cartati.issuer.card.repository;

import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.card.entity.CardLimitPolicy;
import ma.cartati.issuer.card.enums.CardType;
import ma.cartati.issuer.card.enums.IdentificationLevel;
import org.springframework.data.repository.Repository;

public interface CardLimitPolicyRepository extends Repository<CardLimitPolicy, UUID> {
    Optional<CardLimitPolicy> findById(UUID id);
    Optional<CardLimitPolicy> findByTypeAndIdentificationLevelAndRevision(CardType type,
                                                                          IdentificationLevel level, int revision);
}
