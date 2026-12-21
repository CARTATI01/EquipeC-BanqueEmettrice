package ma.cartati.issuer.security;

import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.identity.service.AuthenticatedIdentityContext;
import ma.cartati.issuer.identity.service.IdentityUserDirectory;
import ma.cartati.issuer.integration.UserServiceClient;
import ma.cartati.issuer.integration.UserServiceClient.UserProfile;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
class DelegatedIdentityAdapter implements AuthenticatedIdentityContext, IdentityUserDirectory {

    private final UserServiceClient users;

    DelegatedIdentityAdapter(UserServiceClient users) {
        this.users = users;
    }

    @Override
    public Optional<Actor> currentActor() {
        return delegatedAuthentication()
                .map(authentication -> (UserProfile) authentication.getPrincipal())
                .map(profile -> new Actor(profile.id(), profile.role()));
    }

    @Override
    public Optional<String> findRoleById(UUID userId) {
        Authentication authentication = delegatedAuthentication().orElseThrow(
                () -> new AuthenticationCredentialsNotFoundException("User Service authentication required"));
        return users.findUser((String) authentication.getCredentials(), userId).map(UserProfile::role);
    }

    private Optional<Authentication> delegatedAuthentication() {
        return Optional.ofNullable(SecurityContextHolder.getContext().getAuthentication())
                .filter(Authentication::isAuthenticated)
                .filter(authentication -> authentication.getPrincipal() instanceof UserProfile
                        && authentication.getCredentials() instanceof String);
    }
}
