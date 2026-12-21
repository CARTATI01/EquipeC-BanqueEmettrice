package ma.cartati.issuer.account.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.UUID;
import ma.cartati.issuer.funding.entity.FundingSource;
import ma.cartati.issuer.funding.enums.FundingSourceStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class BankAccountTests {

    private static final UUID HOLDER = UUID.randomUUID();
    private static final UUID OPENER = UUID.randomUUID();
    private static final UUID OTHER_AGENT = UUID.randomUUID();
    private static final Instant OPENED_AT = Instant.parse("2026-01-01T00:00:00Z");
    private static final String NUMBER = "CPT-000000000001";
    private final BankAccount account = new BankAccount(HOLDER, NUMBER, OPENER, OPENED_AT);

    @Test
    void opensAnActiveMadAccountWithZeroBalancesAndNoClosureDetails() {
        assertThat(account.getHolderId()).isEqualTo(HOLDER);
        assertThat(account.getAccountNumber()).isEqualTo(NUMBER);
        assertThat(account.getOpenedBy()).isEqualTo(OPENER);
        assertThat(account.getOpenedAt()).isEqualTo(OPENED_AT);
        assertThat(account.getCurrency()).isEqualTo(Currency.getInstance("MAD"));
        assertThat(account.getStatus()).isEqualTo(FundingSourceStatus.ACTIVE);
        assertThat(account.getBookedBalance()).isZero();
        assertThat(account.getReservedAmount()).isZero();
        assertThat(account.getAvailableBalance()).isZero();
        assertNoClosureDetails();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "CPT-12345678901", "CPT-1234567890123", "CPT-12345678901A",
        "cpt-123456789012", "CPT-123456789012\n"})
    void rejectsInvalidAccountNumbers(String number) {
        assertThatThrownBy(() -> new BankAccount(HOLDER, number, OPENER, OPENED_AT))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void requiresHolderOpeningAgentAndOpeningTime() {
        assertThatThrownBy(() -> new BankAccount(null, NUMBER, OPENER, OPENED_AT))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new BankAccount(HOLDER, NUMBER, null, OPENED_AT))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new BankAccount(HOLDER, NUMBER, OPENER, null))
                .isInstanceOf(NullPointerException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void closesWithTheOpeningAgentOrAnotherAgent(boolean sameAgent) {
        UUID closer = sameAgent ? OPENER : OTHER_AGENT;
        account.close(closer, OPENED_AT);
        assertThat(account.getStatus()).isEqualTo(FundingSourceStatus.CLOSED);
        assertThat(account.getClosedBy()).isEqualTo(closer);
        assertThat(account.getClosedAt()).isEqualTo(OPENED_AT);
    }

    @Test
    void rejectsClosureThroughTheBaseType() {
        FundingSource source = account;
        assertThatThrownBy(source::close).isInstanceOf(IllegalStateException.class);
        assertThat(account.isActive()).isTrue();
        assertNoClosureDetails();
    }

    @Test
    void rejectsInvalidClosureMetadataWithoutChangingTheAccount() {
        assertThatThrownBy(() -> account.close(null, OPENED_AT)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> account.close(OTHER_AGENT, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> account.close(OTHER_AGENT, OPENED_AT.minusSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(account.isActive()).isTrue();
        assertNoClosureDetails();
    }

    @Test
    void refusesClosureWithBookedOrReservedFunds() {
        account.credit(BigDecimal.TEN);
        assertThatThrownBy(() -> account.close(OTHER_AGENT, OPENED_AT)).isInstanceOf(IllegalStateException.class);
        assertThat(account.getReservedAmount()).isZero();
        account.reserve(BigDecimal.ONE);
        assertThatThrownBy(() -> account.close(OTHER_AGENT, OPENED_AT)).isInstanceOf(IllegalStateException.class);
        assertThat(account.getBookedBalance()).isEqualByComparingTo("10.00");
        assertThat(account.getReservedAmount()).isEqualByComparingTo("1.00");
        assertThat(account.isActive()).isTrue();
        assertNoClosureDetails();
    }

    @Test
    void refusesToCloseABlockedAccount() {
        account.block();
        assertThatThrownBy(() -> account.close(OTHER_AGENT, OPENED_AT)).isInstanceOf(IllegalStateException.class);
        assertThat(account.getStatus()).isEqualTo(FundingSourceStatus.BLOCKED);
        assertNoClosureDetails();
    }

    @Test
    void preservesClosureMetadataAndStatusAfterRefusedTransitions() {
        Instant firstDecision = OPENED_AT.plusSeconds(1);
        account.close(OTHER_AGENT, firstDecision);
        assertThatThrownBy(() -> account.close(OPENER, firstDecision.plusSeconds(1)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(account::unblock).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(account::block).isInstanceOf(IllegalStateException.class);
        assertThat(account.getStatus()).isEqualTo(FundingSourceStatus.CLOSED);
        assertThat(account.getClosedBy()).isEqualTo(OTHER_AGENT);
        assertThat(account.getClosedAt()).isEqualTo(firstDecision);
    }

    private void assertNoClosureDetails() {
        assertThat(account.getClosedBy()).isNull();
        assertThat(account.getClosedAt()).isNull();
    }
}
