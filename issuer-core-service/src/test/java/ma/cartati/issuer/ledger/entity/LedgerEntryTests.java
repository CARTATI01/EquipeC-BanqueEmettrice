package ma.cartati.issuer.ledger.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.ledger.enums.LedgerDirection;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class LedgerEntryTests {
    private static final UUID SOURCE = UUID.randomUUID();
    private static final UUID ORIGINAL = UUID.randomUUID();

    @ParameterizedTest
    @ValueSource(strings = {"0", "-0.01", "0.001", "92233720368547758.08"})
    void rejectsInvalidAmounts(String value) {
        assertThatThrownBy(() -> entry(value, "MAD", LedgerEntryType.DEPOSIT, LedgerDirection.CREDIT, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @CsvSource({"DEPOSIT,DEBIT", "RECHARGE,DEBIT", "CAPTURE,CREDIT", "REFUND,DEBIT"})
    void rejectsInconsistentDirection(LedgerEntryType type, LedgerDirection direction) {
        assertThatThrownBy(() -> entry("1", "MAD", type, direction, null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Invalid ledger direction");
    }

    @Test
    void validatesReferencesAndCurrency() {
        assertThatThrownBy(() -> entry("1", "MAD", LedgerEntryType.CAPTURE, LedgerDirection.DEBIT, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> entry("1", "MAD", LedgerEntryType.REFUND, LedgerDirection.CREDIT, "TX", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> entry("1", "MAD", LedgerEntryType.REFUND, LedgerDirection.CREDIT, " ", ORIGINAL))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> entry("1", "MAD", LedgerEntryType.DEPOSIT, LedgerDirection.CREDIT, "TX", ORIGINAL))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> entry("1", "EUR", LedgerEntryType.RECHARGE, LedgerDirection.CREDIT, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void preservesIdentifiersAndAcceptsExactlyRepresentableAmounts() {
        var refund = entry("1.2300", "MAD", LedgerEntryType.REFUND, LedgerDirection.CREDIT, " Tx-A-001 ", ORIGINAL);
        assertThat(refund.getTransactionId()).isEqualTo(" Tx-A-001 ");
        assertThat(refund.getOriginalEntryId()).isEqualTo(ORIGINAL);
        assertThat(refund.getAmount()).isEqualTo(new BigDecimal("1.23"));
        var capture = entry("92233720368547758.07", "MAD", LedgerEntryType.CAPTURE, LedgerDirection.DEBIT, "TX", null);
        assertThat(capture.getAmount().movePointRight(2).longValueExact()).isEqualTo(Long.MAX_VALUE);
    }

    private static LedgerEntry entry(String amount, String currency, LedgerEntryType type, LedgerDirection direction,
                                     String transactionId, UUID original) {
        return new LedgerEntry(SOURCE, "op-1", transactionId, new BigDecimal(amount), currency, direction, type,
                original, Instant.EPOCH);
    }
}
