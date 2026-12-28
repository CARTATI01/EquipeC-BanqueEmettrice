package ma.cartati.issuer.card.security;

import java.nio.file.Path;
import java.util.UUID;
import ma.cartati.issuer.card.repository.CardPanRepository;
import ma.cartati.issuer.card.repository.CardRepository;
import ma.cartati.issuer.card.service.CardPanAttribution;
import ma.cartati.issuer.card.service.PanGenerator;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "issuer.card.crypto", name = "enabled", havingValue = "true")
public class PanCryptographyConfiguration {

    @Bean
    CardVerificationService cardVerificationService(JdbcTemplate jdbc, ManifestPanKeys keys,
            ObjectProvider<PanCardResolver> resolver, @Value("${issuer.card.crypto.environment:}") String environment) {
        return new CardVerificationService(jdbc, environment, resolver, new SoftwareCardVerification(keys));
    }

    @Bean
    CardPanAttribution cardPanAttribution(PanGenerator generator, PanCryptography cryptography,
            CardPanRepository repository, IdempotencyService idempotency, PlatformTransactionManager manager,
            @Value("${spring.datasource.hikari.maximum-pool-size:10}") int poolSize,
            @Value("${issuer.card.crypto.max-concurrent-attributions:0}") int configuredLimit) {
        int limit = configuredLimit == 0 ? poolSize / 2 : configuredLimit;
        return new CardPanAttribution(generator, cryptography, repository, idempotency, manager, poolSize, limit);
    }

    @Bean
    ManifestPanKeys verifiedPanKeys(JdbcTemplate jdbc,
            @Value("${issuer.card.crypto.key-directory:}") String directory,
            @Value("${issuer.card.crypto.trust-key:}") String trustKey,
            @Value("${issuer.card.crypto.environment:}") String environment,
            @Value("${issuer.card.crypto.generation:}") String generation) {
        try {
            if (directory.isBlank()) {
                throw new IllegalArgumentException();
            }
            Path path = Path.of(directory);
            if (!path.isAbsolute()) {
                throw new IllegalArgumentException();
            }
            return new ManifestPanKeys(jdbc, path, trustKey, environment, parseGeneration(generation));
        } catch (IllegalArgumentException failure) {
            throw new IllegalStateException("Invalid card cryptographic configuration");
        }
    }

    @Bean
    PanCryptography panCryptography(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            ManifestPanKeys keys, @Value("${issuer.card.crypto.generation:}") String generation) {
        return new PanCryptography(jdbc, keys, parseGeneration(generation),
                new PanProtection(new PostgresPanNonceSource(jdbc, transactions)));
    }

    @Bean
    @ConditionalOnProperty(prefix = "issuer.card.crypto", name = "resolution-enabled", havingValue = "true")
    PanCardResolver panCardResolver(JdbcTemplate jdbc, CardRepository cards, ManifestPanKeys keys,
            PlatformTransactionManager transactions, @Value("${issuer.card.crypto.generation:}") String generation) {
        return new PanCardResolver(jdbc, cards, keys, keys::verifyAes, parseGeneration(generation), transactions);
    }

    private static UUID parseGeneration(String generation) {
        UUID value = UUID.fromString(generation);
        if (!value.toString().equals(generation)) {
            throw new IllegalArgumentException();
        }
        return value;
    }
}
