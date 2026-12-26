package ma.cartati.issuer.idempotency.repository;

import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.idempotency.entity.IdempotencyRecord;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.repository.Repository;

public interface IdempotencyRecordRepository extends Repository<IdempotencyRecord, UUID> {

    Optional<IdempotencyRecord> findByActorIdAndOperationTypeAndResourceKeyAndIdempotencyKey(
            String actorId, String operationType, String resourceKey, String idempotencyKey);

    IdempotencyRecord saveAndFlush(IdempotencyRecord record);

    @Query(value = "SELECT 1 FROM pg_catalog.pg_advisory_xact_lock(:scope)", nativeQuery = true)
    int lockScope(@Param("scope") long scope);
}
