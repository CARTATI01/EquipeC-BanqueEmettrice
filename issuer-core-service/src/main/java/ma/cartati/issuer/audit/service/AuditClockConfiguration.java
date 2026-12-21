package ma.cartati.issuer.audit.service;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class AuditClockConfiguration {
    @Bean
    Clock auditClock() {
        return Clock.systemUTC();
    }
}
