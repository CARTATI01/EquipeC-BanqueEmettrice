package ma.cartati.issuer.security;

import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.account.service.AccountOpeningAccess;
import ma.cartati.issuer.identity.service.AuthenticatedIdentityContext;
import ma.cartati.issuer.identity.service.IdentityUserDirectory;
import ma.cartati.issuer.integration.UserServiceClient;
import ma.cartati.issuer.integration.UserServiceClient.UserProfile;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
class DelegatedIdentityAdapter implements AuthenticatedIdentityContext, IdentityUserDirectory, AccountOpeningAccess {

    private final UserServiceClient users;

    DelegatedIdentityAdapter(UserServiceClient users) {
        this.users = users;
    }

    @Override
    public Optional<AuthenticatedIdentityContext.Actor> currentActor() {
        return delegatedAuthentication()
                .map(authentication -> (UserProfile) authentication.getPrincipal())
                .map(profile -> new AuthenticatedIdentityContext.Actor(profile.id(), profile.role()));
    }

    @Override
    public Optional<String> findRoleById(UUID userId) {
        return findUser(userId).map(UserProfile::role);
    }

    @Override
    public Optional<AccountOpeningAccess.Actor> authenticatedActor() {
        return delegatedAuthentication().map(authentication -> (UserProfile) authentication.getPrincipal())
                .map(profile -> new AccountOpeningAccess.Actor(profile.id(), profile.role(), profile.status()));
    }

    @Override
    public Optional<Target> findTarget(UUID clientId) {
        return findUser(clientId).map(profile -> new Target(profile.role(), profile.status()));
    }

    private Optional<UserProfile> findUser(UUID userId) {
        Authentication authentication = delegatedAuthentication().orElseThrow(
                () -> new AuthenticationCredentialsNotFoundException("User Service authentication required"));
        return users.findUser((String) authentication.getCredentials(), userId);
    }

    private Optional<Authentication> delegatedAuthentication() {
        return Optional.ofNullable(SecurityContextHolder.getContext().getAuthentication())
                .filter(Authentication::isAuthenticated)
                .filter(authentication -> authentication.getPrincipal() instanceof UserProfile
                        && authentication.getCredentials() instanceof String);
    }
}
