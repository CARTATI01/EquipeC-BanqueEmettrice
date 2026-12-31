package ma.cartati.reconciliation.security;

import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "reconciliation.switch-jwt.enabled", havingValue = "true")
class SwitchJwtConfiguration {
    @Bean
    CompensationSwitchAuthenticator switchJwtAuthenticator(
            @Value("${reconciliation.switch-jwt.secret-base64:}") String secret,
            @Value("${reconciliation.switch-jwt.issuer:}") String issuer,
            @Value("${reconciliation.switch-jwt.subject:}") String subject) {
        return new Hs256CompensationSwitchAuthenticator(secret, issuer, subject, Clock.systemUTC());
    }
}
