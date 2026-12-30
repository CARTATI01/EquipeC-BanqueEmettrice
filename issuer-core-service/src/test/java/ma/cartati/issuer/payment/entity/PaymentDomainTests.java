package ma.cartati.issuer.payment.entity;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.card.entity.Card;
import ma.cartati.issuer.card.entity.CardLimitPolicy;
import ma.cartati.issuer.limit.entity.LimitUsage;
import ma.cartati.issuer.limit.enums.LimitPeriod;
import ma.cartati.issuer.payment.enums.*;
import org.junit.jupiter.api.Test;

class PaymentDomainTests {
    private static final Instant NOW = Instant.parse("2026-12-30T10:00:00Z");
    private final PaymentTransaction payment = new PaymentTransaction("payment", BigDecimal.ONE, "MAD",
            PaymentChannel.ONLINE, "shop", NOW);

    @Test
    void limitsAttemptsAndExpiresAtBoundary() {
        payment.requireOtp();
        byte[] verifier = new byte[32];
        var challenge = new OtpChallenge(payment, verifier, "test", 1, NOW, NOW.plusSeconds(60));
        verifier[0] = 1;
        challenge.recordAttempt(payment, verifier, NOW);
        assertThat(challenge.getStatus()).isEqualTo(OtpChallengeStatus.EXHAUSTED);
        assertThatIllegalStateException().isThrownBy(() -> challenge.recordAttempt(payment, verifier, NOW));
        var expired = new OtpChallenge(payment, verifier, "test", 2, NOW, NOW.plusSeconds(10));
        expired.recordAttempt(payment, verifier, NOW.plusSeconds(10));
        assertThat(expired.getStatus()).isEqualTo(OtpChallengeStatus.EXPIRED);
        assertThat(expired.getAttemptCount()).isZero();
    }

    @Test
    void releasesAnAuthorizedCommitmentOnlyOnce() {
        var card = mock(Card.class);
        when(card.getId()).thenReturn(UUID.randomUUID());
        when(card.getFundingSourceId()).thenReturn(UUID.randomUUID());
        payment.associateCard(card);
        assertThatIllegalStateException().isThrownBy(() -> new FundReservation(payment, null));
        payment.authorize(null, NOW);
        var held = new FundReservation(payment, null);
        payment.markCancelled(PaymentDecisionReason.ISSUER_TIMEOUT, NOW);
        held.settle(payment);
        assertThat(held.getStatus()).isEqualTo(ReservationStatus.RELEASED);
        assertThatIllegalStateException().isThrownBy(() -> held.settle(payment));
    }

    @Test
    void activeCommitmentsCountOnceAgainstTheCardLimit() {
        var card = mock(Card.class);
        var policy = mock(CardLimitPolicy.class);
        when(card.getId()).thenReturn(UUID.randomUUID());
        when(card.getPolicy()).thenReturn(policy);
        when(policy.getMonthlyLimit()).thenReturn(BigDecimal.TEN);
        var usage = new LimitUsage(card, LimitPeriod.MONTHLY, NOW, NOW.plusSeconds(100), NOW);
        usage.reserve(card, BigDecimal.TEN, NOW);
        assertThatIllegalStateException().isThrownBy(() -> usage.reserve(card, BigDecimal.ONE, NOW));
        usage.capture(BigDecimal.ONE, NOW);
        assertThat(usage.getUsed()).isEqualByComparingTo("10");
        usage.release(BigDecimal.ONE, NOW);
        assertThat(usage.getUsed()).isEqualByComparingTo("9");
        assertThatIllegalArgumentException().isThrownBy(() -> usage.reserve(card, BigDecimal.ONE, NOW.plusSeconds(100)));
        assertThatIllegalStateException().isThrownBy(() -> usage.release(BigDecimal.TEN, NOW));
    }
}
