package ma.cartati.issuer.funding.repository;

import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.funding.entity.FundingSource;
import org.springframework.data.repository.Repository;

public interface FundingSourceRepository extends Repository<FundingSource, UUID>, FundingSourceLocking {

    Optional<FundingSource> findById(UUID id);
}
