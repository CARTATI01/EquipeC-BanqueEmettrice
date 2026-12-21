package ma.cartati.issuer;

import java.util.UUID;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

public abstract class IsolatedH2IntegrationTest {

    @DynamicPropertySource
    static void h2Database(DynamicPropertyRegistry properties) {
        String url = "jdbc:h2:mem:cfl33_" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        properties.add("spring.datasource.url", () -> url);
        properties.add("spring.datasource.driver-class-name", () -> "org.h2.Driver");
        properties.add("spring.datasource.username", () -> "sa");
        properties.add("spring.datasource.password", () -> "");
        properties.add("spring.datasource.hikari.jdbc-url", () -> url);
        properties.add("spring.datasource.hikari.username", () -> "sa");
        properties.add("spring.datasource.hikari.password", () -> "");
        properties.add("spring.flyway.enabled", () -> true);
        properties.add("spring.flyway.url", () -> url);
        properties.add("spring.flyway.user", () -> "sa");
        properties.add("spring.flyway.password", () -> "");
        properties.add("spring.flyway.clean-disabled", () -> true);
        properties.add("spring.flyway.locations", () -> "classpath:db/migration");
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        properties.add("spring.sql.init.mode", () -> "never");
    }
}
