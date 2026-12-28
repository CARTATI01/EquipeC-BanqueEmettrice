package ma.cartati.issuer.card.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SoftwareCardVerificationTests {

    private static final UUID VERSION = UUID.randomUUID();
    private static final YearMonth EXPIRATION = YearMonth.of(2025, 4);

    @Test
    void matchesIndependentVectorAndKeepsLeadingZeroes() {
        var first = new SoftwareCardVerification(SoftwareCardVerificationTests::fixtureKey);
        var second = new SoftwareCardVerification(SoftwareCardVerificationTests::fixtureKey);
        byte[] pan = "9504000100000001".getBytes(StandardCharsets.US_ASCII);
        assertThat(first.generate(VERSION, pan, EXPIRATION)).containsExactly((byte) '0', (byte) '6', (byte) '7');
        assertThat(second.generate(VERSION, pan, EXPIRATION)).isEqualTo(first.generate(VERSION, pan, EXPIRATION));
    }

    @Test
    void rejectsBadInputAndUnavailableVersion() {
        var provider = new SoftwareCardVerification(SoftwareCardVerificationTests::fixtureKey);
        assertThatThrownBy(() -> provider.generate(VERSION, new byte[16], EXPIRATION))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Invalid card verification input");
        assertThatThrownBy(() -> provider.validate(UUID.randomUUID()))
                .isInstanceOf(IllegalStateException.class).hasMessage("Card verification unavailable");
    }

    private static byte[] fixtureKey(UUID version, String usage) {
        assertThat(usage).isEqualTo("cvv");
        if (!VERSION.equals(version)) {
            throw CardVerificationService.unavailable();
        }
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) 4);
        return key;
    }
}
