package ma.cartati.issuer.identity.repository;

import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.identity.entity.IdentityVerification;
import org.springframework.data.jpa.repository.JpaRepository;

public interface IdentityVerificationRepository extends JpaRepository<IdentityVerification, UUID> {

    Optional<IdentityVerification> findByClientId(UUID clientId);
}
