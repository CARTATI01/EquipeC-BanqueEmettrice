package ma.cartati.issuer.deposit.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DepositTests {
    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final UUID AGENT = UUID.randomUUID();

    @ParameterizedTest
    @ValueSource(strings = {"0", "-0.01", "0.001", "92233720368547758.08"})
    void rejectsInvalidAmounts(String amount) {
        assertThatThrownBy(() -> new Deposit(ACCOUNT, "op", new BigDecimal(amount), "MAD", AGENT, Instant.EPOCH))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void keepsTheOperationAndAgentAndAcceptsTheMaximumExactAmount() {
        var deposit = new Deposit(ACCOUNT, " Op-001 ", BigDecimal.valueOf(Long.MAX_VALUE, 2), "MAD", AGENT,
                Instant.EPOCH);
        assertThat(deposit.getAmount().movePointRight(2).longValueExact()).isEqualTo(Long.MAX_VALUE);
        assertThat(deposit.getOperationId()).isEqualTo(" Op-001 ");
        assertThat(deposit.getPerformedBy()).isEqualTo(AGENT);
    }
}
