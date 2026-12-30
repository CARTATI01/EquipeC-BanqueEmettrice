package ma.cartati.issuer.card.jwe;

import java.time.Clock;
import ma.cartati.issuer.card.config.CardPanProperties;
import ma.cartati.issuer.card.security.CardVerificationService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "issuer.card.jwe.enabled", havingValue = "true")
@EnableConfigurationProperties(JweProperties.class)
class JweConfiguration {
    @Bean
    JweKeyProvider jweKeyProvider(JweProperties properties, @Qualifier("bankAccountClock") Clock clock) {
        return new JweKeyProvider(properties, clock);
    }

    @Bean
    CardEncryptionKeyService cardEncryptionKeyService(JweKeyProvider keys, @Qualifier("bankAccountClock") Clock clock) {
        return new CardEncryptionKeyService(keys, clock);
    }

    @Bean
    JweDecryptionService jweDecryptionService(JweKeyProvider keys, ObjectProvider<JweCardPayloadDecoder> decoder,
            ObjectProvider<CardVerificationService> verifier, CardPanProperties pan) {
        return new JweDecryptionService(keys, decoder, verifier, pan.bin());
    }

    @Bean
    @ConditionalOnProperty(name = "issuer.card.jwe.draft-payload-enabled", havingValue = "true")
    JweCardPayloadDecoder draftJweCardPayloadDecoder() {
        return new DraftJweCardPayloadDecoder();
    }
}
