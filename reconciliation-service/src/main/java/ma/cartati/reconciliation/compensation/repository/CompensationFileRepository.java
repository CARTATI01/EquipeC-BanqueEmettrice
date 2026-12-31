package ma.cartati.reconciliation.compensation.repository;

import java.util.Optional;
import java.util.UUID;
import jakarta.persistence.LockModeType;
import ma.cartati.reconciliation.compensation.entity.CompensationFile;
import org.springframework.data.repository.Repository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface CompensationFileRepository extends Repository<CompensationFile, UUID> {
    CompensationFile save(CompensationFile file);
    CompensationFile saveAndFlush(CompensationFile file);
    Optional<CompensationFile> findByFileId(String fileId);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select f from CompensationFile f where f.fileId = :fileId")
    Optional<CompensationFile> findByFileIdForUpdate(String fileId);
}
