package ma.cartati.issuer.account.service;

import java.util.Optional;
import java.util.UUID;

public interface AccountOpeningAccess {
    Optional<Actor> authenticatedActor();

    Optional<Target> findTarget(UUID clientId);

    record Actor(UUID id, String role, String status) {
        public Actor(UUID id, String role) {
            this(id, role, null);
        }
    }

    record Target(String role, String status) {
    }
}
