package ma.cartati.issuer.card.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.security.SecureRandom;
import ma.cartati.issuer.card.config.CardPanProperties;
import org.junit.jupiter.api.Test;

class PanGeneratorTests {
    @Test
    void generatesSixteenAsciiDigitsWithTheConfiguredPrefixAndValidChecksum() {
        var generator = new PanGenerator(new CardPanProperties("95040001"), new SecureRandom());
        var pan = generator.generateCandidate();
        assertThat(pan.matches("95040001[0-9]{8}")).isTrue();
        assertThat(PanLuhn.isValid(pan)).isTrue();
    }

    @Test
    void keepsTheSevenIndividualDigitsIncludingLeadingZeros() {
        var random = mock(SecureRandom.class);
        when(random.nextInt(10)).thenReturn(0, 0, 0, 0, 0, 0, 1);
        var generator = new PanGenerator(new CardPanProperties("95040001"), random);
        assertThat(generator.generateCandidate()).isEqualTo("9504000100000019");
        verify(random, times(7)).nextInt(10);
    }
}
