package ma.cartati.issuer.idempotency.repository;

import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.idempotency.entity.IdempotencyRecord;
import org.springframework.data.repository.Repository;

public interface IdempotencyRecordRepository extends Repository<IdempotencyRecord, UUID> {

    Optional<IdempotencyRecord> findByActorIdAndOperationTypeAndResourceKeyAndIdempotencyKey(
            String actorId, String operationType, String resourceKey, String idempotencyKey);

    IdempotencyRecord saveAndFlush(IdempotencyRecord record);
}
