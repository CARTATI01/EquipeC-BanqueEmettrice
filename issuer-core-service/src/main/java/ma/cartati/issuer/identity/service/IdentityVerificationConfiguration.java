package ma.cartati.issuer.identity.service;

import java.time.Clock;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.identity.repository.IdentityVerificationRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class IdentityVerificationConfiguration {

    @Bean
    IdentityVerificationService identityVerificationService(AuthenticatedIdentityContext authentication,
            IdentityUserDirectory users, IdentityVerificationRepository repository,
            IdentityVerificationDecisionWriter writer, IdempotencyService idempotency) {
        return new IdentityVerificationService(authentication, users, repository, writer,
                idempotency, Clock.systemUTC());
    }
}
