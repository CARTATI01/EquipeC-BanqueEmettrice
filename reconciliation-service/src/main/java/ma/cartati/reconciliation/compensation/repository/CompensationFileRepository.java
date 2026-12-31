package ma.cartati.reconciliation.compensation.repository;

import java.util.Optional;
import java.util.UUID;
import ma.cartati.reconciliation.compensation.entity.CompensationFile;
import org.springframework.data.repository.Repository;

public interface CompensationFileRepository extends Repository<CompensationFile, UUID> {
    CompensationFile save(CompensationFile file);
    CompensationFile saveAndFlush(CompensationFile file);
    Optional<CompensationFile> findByFileId(String fileId);
}
