package ma.cartati.issuer.account.service;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class BankAccountConfiguration {
    @Bean
    Clock bankAccountClock() {
        return Clock.systemUTC();
    }
}
