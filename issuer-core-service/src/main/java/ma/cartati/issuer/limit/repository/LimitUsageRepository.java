package ma.cartati.issuer.limit.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.limit.entity.LimitUsage;
import ma.cartati.issuer.limit.enums.LimitPeriod;
import org.springframework.data.repository.Repository;

public interface LimitUsageRepository extends Repository<LimitUsage, UUID> {
    LimitUsage save(LimitUsage record);
    Optional<LimitUsage> findByCardIdAndPeriodTypeAndPeriodStart(UUID cardId, LimitPeriod periodType, Instant periodStart);
}
