package ma.cartati.issuer;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class SwaggerProfileConfigurationTests {

    @ParameterizedTest
    @CsvSource({
            "local, org.h2.Driver, classpath:db/migration",
            "docker, org.postgresql.Driver, 'classpath:db/migration,classpath:db/postgresql'"
    })
    void swaggerOnlyAddsSpringdocProperties(String profile, String driver, String migrationLocations) {
        var base = environment(profile);
        var swagger = environment(profile + ",swagger");

        for (String key : new String[]{"springdoc.api-docs.enabled", "springdoc.swagger-ui.enabled"}) {
            assertThat(base.getProperty(key, Boolean.class)).isFalse();
            assertThat(swagger.getProperty(key, Boolean.class)).isTrue();
        }
        assertThat(swagger.getProperty("spring.datasource.driver-class-name")).isEqualTo(driver);
        assertThat(swagger.getProperty("spring.flyway.locations")).isEqualTo(migrationLocations);
        var source = swagger.getPropertySources().stream()
                .filter(candidate -> candidate.getName().contains("application-swagger.yml"))
                .findFirst().orElseThrow();
        assertThat(((EnumerablePropertySource<?>) source).getPropertyNames())
                .isNotEmpty().allMatch(key -> key.startsWith("springdoc."));
    }

    private StandardEnvironment environment(String profiles) {
        var environment = new StandardEnvironment();
        var sources = environment.getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        sources.addFirst(new MapPropertySource("test profiles", Map.of(
                "spring.profiles.active", profiles,
                "spring.config.location", "classpath:/")));
        ConfigDataEnvironmentPostProcessor.applyTo(environment);
        return environment;
    }
}
