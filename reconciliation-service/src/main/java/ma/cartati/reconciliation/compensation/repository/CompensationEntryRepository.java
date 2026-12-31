package ma.cartati.reconciliation.compensation.repository;

import java.util.UUID;
import ma.cartati.reconciliation.compensation.entity.CompensationEntry;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.repository.Repository;

public interface CompensationEntryRepository extends Repository<CompensationEntry, UUID> {
    Slice<CompensationEntry> findByFile_FileIdOrderByPositionAsc(String fileId, Pageable page);
}
