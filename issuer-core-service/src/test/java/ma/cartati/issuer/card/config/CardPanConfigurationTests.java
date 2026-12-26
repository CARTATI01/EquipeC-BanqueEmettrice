package ma.cartati.issuer.card.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import ma.cartati.issuer.card.service.PanGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class CardPanConfigurationTests {
    private static final String SYSTEM_ENV = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> context.getEnvironment().getPropertySources().remove(SYSTEM_ENV))
            .withUserConfiguration(CardPanConfiguration.class);

    @Test
    void failsToStartWithoutABin() {
        runner.run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("issuer.card");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "9504000", "950400011", "9504000A", "９５０４０００１", "٩٥٠٤٠٠٠١", "9504 001"})
    void failsToStartWithAnInvalidBin(String bin) {
        withEnvironmentBin(bin).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("issuer.card");
        });
    }

    @Test
    void bindsTheAcademicBinFromAnEnvironmentVariable() {
        withEnvironmentBin("95040001").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(CardPanProperties.class).bin()).isEqualTo("95040001");
            assertThat(context).hasSingleBean(PanGenerator.class);
        });
    }

    @Test
    void supportsAnAlternativeBinVerbatim() {
        runner.withPropertyValues("issuer.card.bin=01234567").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(CardPanProperties.class).bin()).isEqualTo("01234567");
            assertThat(context.getBean(PanGenerator.class).generateCandidate().startsWith("01234567")).isTrue();
        });
    }

    private ApplicationContextRunner withEnvironmentBin(String bin) {
        return runner.withInitializer(context -> context.getEnvironment().getPropertySources()
                .addFirst(new SystemEnvironmentPropertySource(SYSTEM_ENV, Map.of("ISSUER_CARD_BIN", bin))));
    }
}
