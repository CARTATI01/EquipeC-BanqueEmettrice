package ma.cartati.issuer.card.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import java.math.BigDecimal;
import ma.cartati.issuer.card.enums.CardType;
import ma.cartati.issuer.card.enums.IdentificationLevel;
import org.junit.jupiter.api.Test;

class CardLimitPolicyTests {
    @Test
    void distinguishesIdentificationScopesAndKeepsExactCents() {
        var policy = new CardLimitPolicy(UUID.randomUUID(), CardType.PREPAID, IdentificationLevel.ANONYMOUS,
                1, new BigDecimal("1.23"), new BigDecimal("9.87"), BigDecimal.TEN, null);
        assertThat(policy.getScope()).isEqualTo("PREPAID_ANONYMOUS");
        assertThat(policy.getDailyLimit()).isEqualTo(new BigDecimal("1.23"));
        assertThat(policy.getMonthlyLimit()).isEqualTo(new BigDecimal("9.87"));
    }

    @Test
    void rejectsMissingOrMismatchedProductLimits() {
        assertThatThrownBy(() -> new CardLimitPolicy(UUID.randomUUID(), CardType.PREPAID, null,
                1, BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CardLimitPolicy(UUID.randomUUID(), CardType.VIRTUAL, null,
                1, BigDecimal.ONE, BigDecimal.TEN, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CardLimitPolicy(UUID.randomUUID(), CardType.CLASSIC, null,
                1, BigDecimal.TEN, BigDecimal.ONE, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CardLimitPolicy(UUID.randomUUID(), CardType.CLASSIC, null,
                1, new BigDecimal("0.001"), BigDecimal.ONE, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CardLimitPolicy(UUID.randomUUID(), CardType.CLASSIC, null,
                1, BigDecimal.ONE, new BigDecimal("92233720368547758.08"), null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
