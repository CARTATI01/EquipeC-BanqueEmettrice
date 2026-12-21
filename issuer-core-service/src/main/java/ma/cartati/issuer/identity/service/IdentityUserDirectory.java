package ma.cartati.issuer.identity.service;

import java.util.Optional;
import java.util.UUID;

public interface IdentityUserDirectory {

    /**
     * Returns the role of the requested user. An empty result means the user does not exist.
     * Authorization and availability failures must propagate as errors.
     */
    Optional<String> findRoleById(UUID userId);
}
