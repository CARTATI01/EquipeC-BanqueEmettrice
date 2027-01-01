package ma.cartati.reconciliation.compensation.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "reconciliation.compensation.integrity.enabled", havingValue = "true")
class CompensationIntegrityConfiguration {
    @Bean
    CompensationIntegrityCryptography compensationIntegrityCryptography(
            @Value("${CLEARING_HMAC_SECRET:${reconciliation.compensation.integrity.secret-base64:}}") String secret) {
        return new CompensationIntegrityCryptography(secret);
    }
}
