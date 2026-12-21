package ma.cartati.issuer.audit.service;

import java.util.UUID;
import ma.cartati.issuer.audit.enums.AuditActorRole;
import ma.cartati.issuer.integration.UserServiceClient.UserProfile;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
public class AuditActorContext {

    Actor requireActor() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UserProfile profile)) {
            throw new AuthenticationCredentialsNotFoundException("Authenticated audit actor required");
        }
        return new Actor(profile.id(), AuditActorRole.valueOf(profile.role()));
    }

    record Actor(UUID id, AuditActorRole role) {
    }
}
