package ma.cartati.issuer.identity.service;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public interface AuthenticatedIdentityContext {

    /**
     * Returns the actor from the trusted authentication context, never from request data.
     */
    Optional<Actor> currentActor();

    record Actor(UUID id, String role) {
        public Actor {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(role, "role");
        }
    }
}
