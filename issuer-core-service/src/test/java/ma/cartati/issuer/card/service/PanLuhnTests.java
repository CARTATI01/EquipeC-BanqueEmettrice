package ma.cartati.issuer.card.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class PanLuhnTests {
    @ParameterizedTest
    @CsvSource({"123456789012345,2", "000000000000001,8", "950400010000000,1"})
    void matchesIndependentReferenceVectors(String body, char digit) {
        assertThat(PanLuhn.checkDigit(body)).isEqualTo(digit);
        assertThat(PanLuhn.isValid(body + digit)).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"123", "1234567890123456", "12345678901234X", "12345678901234９"})
    void rejectsInvalidBodies(String body) {
        assertThatThrownBy(() -> PanLuhn.checkDigit(body))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("PAN body must contain exactly fifteen ASCII digits");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"1234567890123453", "123456789012345", "12345678901234522",
            "123456789012345２", " 123456789012345", "123456789012345X"})
    void rejectsInvalidCompletePans(String pan) {
        assertThat(PanLuhn.isValid(pan)).isFalse();
    }
}
