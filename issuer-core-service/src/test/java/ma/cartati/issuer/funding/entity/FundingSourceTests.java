package ma.cartati.issuer.funding.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.UUID;
import java.util.function.Consumer;
import ma.cartati.issuer.funding.enums.FundingSourceStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class FundingSourceTests {

    private static final UUID HOLDER = UUID.randomUUID();
    private static final Currency MAD = Currency.getInstance("MAD");
    private final FundingSource source = new TestFundingSource(MAD);

    @Test
    void startsActiveWithZeroBalancesAndMadCurrency() {
        assertThat(source.getStatus()).isEqualTo(FundingSourceStatus.ACTIVE);
        assertThat(source.isActive()).isTrue();
        assertThat(source.getHolderId()).isEqualTo(HOLDER);
        assertThat(source.getCurrency()).isEqualTo(MAD);
        assertBalances("0.00", "0.00", "0.00");
    }

    @Test
    void rejectsUnsupportedCurrency() {
        assertThatThrownBy(() -> new TestFundingSource(Currency.getInstance("EUR")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void creditsAndReservesTheExactAvailableBalance() {
        source.credit(new BigDecimal("10.000"));
        source.reserve(new BigDecimal("2.25"));
        assertBalances("10.00", "2.25", "7.75");
        source.reserve(new BigDecimal("7.75"));
        assertBalances("10.00", "10.00", "0.00");
        rejectsOperation(FundingSource::reserve, new BigDecimal("0.01"));
        assertBalances("10.00", "10.00", "0.00");
    }

    @Test
    void capturesAndReleasesOnlyReservedFunds() {
        source.credit(BigDecimal.TEN);
        source.reserve(new BigDecimal("8"));
        source.capture(new BigDecimal("3"));
        assertBalances("7.00", "5.00", "2.00");
        source.release(new BigDecimal("2"));
        assertBalances("7.00", "3.00", "4.00");
        rejectsOperation(FundingSource::capture, new BigDecimal("3.01"));
        rejectsOperation(FundingSource::release, new BigDecimal("3.01"));
        assertBalances("7.00", "3.00", "4.00");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"0", "-0.01", "0.001", "92233720368547758.08"})
    void rejectsInvalidAmountsBeforeChangingBalances(String value) {
        BigDecimal amount = value == null ? null : new BigDecimal(value);
        source.credit(BigDecimal.TEN);
        source.reserve(BigDecimal.ONE);
        assertInvalidAmount(source::credit, amount);
        assertInvalidAmount(source::reserve, amount);
        assertInvalidAmount(source::capture, amount);
        assertInvalidAmount(source::release, amount);
        assertBalances("10.00", "1.00", "9.00");
    }

    @Test
    void acceptsMaxInt64CentsButRejectsOverflow() {
        source.credit(BigDecimal.valueOf(Long.MAX_VALUE, 2));
        rejectsOperation(FundingSource::credit, new BigDecimal("0.01"));
        assertBalances("92233720368547758.07", "0.00", "92233720368547758.07");
    }

    @Test
    void blockedSourceCanSettleReservationsAndBeReactivated() {
        source.credit(BigDecimal.TEN);
        source.reserve(new BigDecimal("8"));
        source.block();
        assertThat(source.isActive()).isFalse();
        assertThat(source.getStatus()).isEqualTo(FundingSourceStatus.BLOCKED);
        rejectsOperation(FundingSource::credit, BigDecimal.ONE);
        rejectsOperation(FundingSource::reserve, BigDecimal.ONE);
        assertBalances("10.00", "8.00", "2.00");
        source.capture(new BigDecimal("3"));
        source.release(new BigDecimal("5"));
        assertBalances("7.00", "0.00", "7.00");
        source.unblock();
        assertThat(source.isActive()).isTrue();
    }

    @Test
    void cannotCloseWithEitherNonZeroBalance() {
        source.credit(BigDecimal.TEN);
        assertThatThrownBy(source::close).isInstanceOf(IllegalStateException.class);
        source.reserve(BigDecimal.TEN);
        assertThatThrownBy(source::close).isInstanceOf(IllegalStateException.class);
        assertThat(source.isActive()).isTrue();
        assertBalances("10.00", "10.00", "0.00");
        source.capture(BigDecimal.TEN);
        source.close();
        assertThat(source.getStatus()).isEqualTo(FundingSourceStatus.CLOSED);
    }

    @Test
    void rejectsTransitionsOutsideTheAllowedSequence() {
        assertThatThrownBy(source::unblock).isInstanceOf(IllegalStateException.class);
        source.block();
        assertThatThrownBy(source::block).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(source::close).isInstanceOf(IllegalStateException.class);
        source.unblock();
        source.close();
        assertThatThrownBy(source::close).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(source::block).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(source::unblock).isInstanceOf(IllegalStateException.class);
        assertThat(source.getStatus()).isEqualTo(FundingSourceStatus.CLOSED);
    }

    @Test
    void closedSourceRejectsAllFinancialOperations() {
        source.close();
        rejectsOperation(FundingSource::credit, BigDecimal.ONE);
        rejectsOperation(FundingSource::reserve, BigDecimal.ONE);
        rejectsOperation(FundingSource::capture, BigDecimal.ONE);
        rejectsOperation(FundingSource::release, BigDecimal.ONE);
        assertBalances("0.00", "0.00", "0.00");
    }

    private void rejectsOperation(java.util.function.BiConsumer<FundingSource, BigDecimal> operation, BigDecimal amount) {
        assertThatThrownBy(() -> operation.accept(source, amount)).isInstanceOf(IllegalStateException.class);
    }

    private void assertInvalidAmount(Consumer<BigDecimal> operation, BigDecimal amount) {
        assertThatThrownBy(() -> operation.accept(amount)).isInstanceOf(IllegalArgumentException.class);
    }

    private void assertBalances(String booked, String reserved, String available) {
        assertThat(source.getBookedBalance()).isEqualTo(new BigDecimal(booked));
        assertThat(source.getReservedAmount()).isEqualTo(new BigDecimal(reserved));
        assertThat(source.getAvailableBalance()).isEqualTo(new BigDecimal(available));
    }

    private static class TestFundingSource extends FundingSource {
        TestFundingSource(Currency currency) {
            super(HOLDER, currency);
        }
    }
}
