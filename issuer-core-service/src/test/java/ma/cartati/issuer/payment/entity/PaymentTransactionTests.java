package ma.cartati.issuer.payment.entity;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.card.entity.Card;
import ma.cartati.issuer.ledger.entity.LedgerEntry;
import ma.cartati.issuer.ledger.enums.LedgerDirection;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;
import ma.cartati.issuer.payment.enums.PaymentChannel;
import ma.cartati.issuer.payment.enums.PaymentDecisionReason;
import ma.cartati.issuer.payment.enums.PaymentStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.EnumSource;

class PaymentTransactionTests {
    private static final Instant NOW = Instant.parse("2026-12-30T10:00:00Z");
    private static final BigDecimal AMOUNT = new BigDecimal("10.25");
    private final PaymentTransaction payment = new PaymentTransaction("Tx-A", AMOUNT, "MAD", PaymentChannel.ONLINE, "shop", NOW);

    private void identify() {
        Card card = mock(Card.class);
        when(card.getId()).thenReturn(UUID.randomUUID());
        when(card.getFundingSourceId()).thenReturn(UUID.randomUUID());
        payment.associateCard(card);
        assertThat(payment.getCardId()).isEqualTo(card.getId());
        assertThat(payment.getFundingSourceId()).isEqualTo(card.getFundingSourceId());
        assertThatIllegalStateException().isThrownBy(() -> payment.associateCard(card));
    }

    @ParameterizedTest
    @EnumSource(value = PaymentDecisionReason.class, mode = EnumSource.Mode.EXCLUDE,
            names = {"OTP_REQUIRED", "ISSUER_TIMEOUT", "MERCHANT_CANCELLATION"})
    void refusalIsFinalAndCannotCreateAReservation(PaymentDecisionReason reason) {
        identify();
        payment.refuse(reason);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUSEE);
        assertThat(payment.getDecisionReason()).isEqualTo(reason);
        assertThat(payment.getAuthorizationCode()).isNull();
        assertThatIllegalStateException().isThrownBy(() -> new FundReservation(payment, null));
        assertThatIllegalStateException().isThrownBy(() -> payment.markCancelled(
                PaymentDecisionReason.ISSUER_TIMEOUT, NOW));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "0.001", "92233720368547758.08"})
    void rejectsInvalidMoney(BigDecimal amount) {
        assertThatIllegalArgumentException().isThrownBy(() ->
                new PaymentTransaction("A", amount, "MAD", PaymentChannel.ONLINE, "shop", NOW));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "a\nb"})
    void rejectsInvalidReferences(String input) {
        assertThatIllegalArgumentException().isThrownBy(() ->
                new PaymentTransaction(input, AMOUNT, "MAD", PaymentChannel.ONLINE, "shop", NOW));
        assertThatIllegalArgumentException().isThrownBy(() ->
                new PaymentTransaction("A", AMOUNT, "MAD", PaymentChannel.ONLINE, input, NOW));
        assertThat(payment.isPending()).isTrue();
    }

    @Test
    void preservesExternalValuesAndExactCents() {
        var max = BigDecimal.valueOf(Long.MAX_VALUE, 2);
        var other = new PaymentTransaction("a-B", max.setScale(3), "MAD", PaymentChannel.TERMINAL, "shop", NOW.plusNanos(999));
        assertThat(other.getAmount()).isEqualTo(max);
        assertThat(other.getId()).isNotEqualTo(payment.getId());
        assertThat(other.getTransactionId()).isEqualTo("a-B");
        assertThat(other.getCreatedAt()).isEqualTo(NOW);
        assertThatIllegalArgumentException().isThrownBy(() ->
                new PaymentTransaction("A", AMOUNT, "EUR", PaymentChannel.ONLINE, "shop", NOW));
    }

    @Test
    void refusalBeforeIdentificationIsFinal() {
        assertThatIllegalStateException().isThrownBy(() -> payment.authorize(null, NOW));
        payment.refuse(PaymentDecisionReason.CARD_EXPIRED);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUSEE);
        assertThatIllegalStateException().isThrownBy(() -> payment.authorize(null, NOW));
        assertThatIllegalStateException().isThrownBy(() -> payment.refuse(PaymentDecisionReason.INVALID_OTP));
    }

    @Test
    void pendingCancellationPreventsLateAuthorization() {
        payment.requireOtp();
        assertThat(payment.getDecisionReason()).isEqualTo(PaymentDecisionReason.OTP_REQUIRED);
        payment.markCancelled(PaymentDecisionReason.ISSUER_TIMEOUT, NOW);
        assertThat(payment.getAuthorizedAt()).isNull();
        assertThat(payment.getDecisionReason()).isEqualTo(PaymentDecisionReason.ISSUER_TIMEOUT);
        assertThatIllegalStateException().isThrownBy(() -> payment.authorize(null, NOW));
        assertThatIllegalStateException().isThrownBy(payment::requireOtp);
        assertThatIllegalStateException().isThrownBy(() -> payment.refuse(PaymentDecisionReason.INVALID_OTP));
    }

    @Test
    void rejectsMismatchedReasonsAndInvalidChronology() {
        assertThatIllegalArgumentException().isThrownBy(() -> payment.refuse(PaymentDecisionReason.OTP_REQUIRED));
        assertThatIllegalArgumentException().isThrownBy(() -> payment.refuse(PaymentDecisionReason.ISSUER_TIMEOUT));
        assertThatIllegalArgumentException().isThrownBy(() -> payment.markCancelled(PaymentDecisionReason.CARD_BLOCKED, NOW));
        assertThatIllegalArgumentException().isThrownBy(() ->
                payment.markCancelled(PaymentDecisionReason.ISSUER_TIMEOUT, NOW.minusSeconds(1)));
        assertThat(payment.isPending()).isTrue();
        assertThat(payment.getDecisionReason()).isNull();
    }

    @Test
    void cancellationPreservesAuthorizationAndCannotBeCaptured() {
        identify();
        assertThatIllegalArgumentException().isThrownBy(() -> payment.authorize(null, NOW.minusSeconds(1)));
        assertThat(payment.isPending()).isTrue();
        payment.requireOtp();
        payment.authorize("test-approval", NOW);
        assertThat(payment.getDecisionReason()).isNull();
        assertThatIllegalArgumentException().isThrownBy(() -> payment.markCancelled(PaymentDecisionReason.ISSUER_TIMEOUT, NOW.minusSeconds(1)));
        payment.markCancelled(PaymentDecisionReason.MERCHANT_CANCELLATION, NOW);
        assertThat(payment.getAuthorizationCode()).isEqualTo("test-approval");
        assertThat(payment.getDecisionReason()).isEqualTo(PaymentDecisionReason.MERCHANT_CANCELLATION);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.ANNULEE);
        assertThatIllegalStateException().isThrownBy(() -> payment.markCaptured(null));
    }

    @Test
    void partialAndFinalRefundsKeepTheOriginalCaptureReference() {
        identify();
        payment.authorize("test-code", NOW);
        var source = payment.getFundingSourceId();
        var debit = capture(source, payment.getTransactionId(), AMOUNT, NOW);
        payment.markCaptured(debit);
        var first = new Refund(payment, new LedgerEntry(source, "credit-one", payment.getTransactionId(),
                new BigDecimal("4.25"), "MAD", LedgerDirection.CREDIT, LedgerEntryType.REFUND, debit.getId(), NOW));
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CAPTUREE);
        assertThat(first.getPaymentTransactionId()).isEqualTo(payment.getId());
        assertThatIllegalArgumentException().isThrownBy(() -> new Refund(payment,
                new LedgerEntry(source, "wrong-credit", payment.getTransactionId(), BigDecimal.ONE, "MAD",
                        LedgerDirection.CREDIT, LedgerEntryType.REFUND, UUID.randomUUID(), NOW)));
        var last = new Refund(payment, new LedgerEntry(source, "credit-two", payment.getTransactionId(),
                new BigDecimal("6.00"), "MAD", LedgerDirection.CREDIT, LedgerEntryType.REFUND, debit.getId(), NOW));
        payment.markFullyRefunded(first.getAmount().add(last.getAmount()));
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REMBOURSEE);
        assertThat(payment.getCaptureLedgerEntryId()).isEqualTo(debit.getId());
    }

    @Test
    void requiresMatchingFullCaptureAndFullRefund() {
        identify();
        payment.authorize(null, NOW);
        UUID source = payment.getFundingSourceId();
        for (var invalid : java.util.List.of(
                capture(UUID.randomUUID(), "Tx-A", AMOUNT, NOW),
                capture(source, "other", AMOUNT, NOW),
                capture(source, "Tx-A", BigDecimal.ONE, NOW),
                capture(source, "Tx-A", AMOUNT, NOW.minusSeconds(1)))) {
            assertThatIllegalArgumentException().isThrownBy(() -> payment.markCaptured(invalid));
            assertThat(payment.isAuthorized()).isTrue();
            assertThat(payment.getCaptureLedgerEntryId()).isNull();
        }
        var entry = capture(source, "Tx-A", AMOUNT, NOW);
        payment.markCaptured(entry);
        assertThat(payment.getCaptureLedgerEntryId()).isEqualTo(entry.getId());
        assertThatIllegalStateException().isThrownBy(() -> payment.markCaptured(entry));
        assertThatIllegalStateException().isThrownBy(() -> payment.markCancelled(PaymentDecisionReason.ISSUER_TIMEOUT, NOW));
        assertThatIllegalArgumentException().isThrownBy(() -> payment.markFullyRefunded(BigDecimal.ONE));
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CAPTUREE);
        payment.markFullyRefunded(AMOUNT);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REMBOURSEE);
    }

    private LedgerEntry capture(UUID source, String reference, BigDecimal amount, Instant time) {
        return new LedgerEntry(source, "capture-test", reference, amount, "MAD",
                LedgerDirection.DEBIT, LedgerEntryType.CAPTURE, null, time);
    }
}
