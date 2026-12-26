package ma.cartati.issuer.card.config;

import java.security.SecureRandom;
import ma.cartati.issuer.card.service.PanGenerator;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CardPanProperties.class)
class CardPanConfiguration {
    @Bean
    PanGenerator panGenerator(CardPanProperties properties) {
        return new PanGenerator(properties, new SecureRandom());
    }
}
