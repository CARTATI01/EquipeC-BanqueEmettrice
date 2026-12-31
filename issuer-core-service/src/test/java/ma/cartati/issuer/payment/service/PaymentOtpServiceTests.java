package ma.cartati.issuer.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.payment.entity.OtpChallenge;
import ma.cartati.issuer.payment.entity.PaymentTransaction;
import ma.cartati.issuer.payment.enums.OtpChallengeStatus;
import ma.cartati.issuer.payment.enums.PaymentDecisionReason;
import ma.cartati.issuer.payment.repository.OtpChallengeRepository;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class PaymentOtpServiceTests {
    private final Instant now = Instant.parse("2026-12-15T12:00:00Z");
    private final UUID holder = UUID.randomUUID();
    private final PaymentTransaction payment = mock(PaymentTransaction.class);
    private final OtpChallengeRepository challenges = mock(OtpChallengeRepository.class);
    private final char[] delivered = new char[6];
    private final PaymentOtpService otp;

    PaymentOtpServiceTests() {
        when(payment.getId()).thenReturn(UUID.randomUUID());
        when(payment.isPending()).thenReturn(true);
        when(payment.getCreatedAt()).thenReturn(now);
        when(payment.getDecisionReason()).thenReturn(PaymentDecisionReason.OTP_REQUIRED);
        when(challenges.saveAndFlush(any())).thenAnswer(call -> {
            OtpChallenge challenge = call.getArgument(0);
            when(challenges.findByPaymentTransactionId(payment.getId())).thenReturn(Optional.of(challenge));
            return challenge;
        });
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        var environment = new MockEnvironment()
                .withProperty("issuer.payment.otp.key", Base64.getEncoder().encodeToString(key))
                .withProperty("issuer.payment.otp.key-version", "test")
                .withProperty("issuer.payment.otp.ttl-seconds", "180")
                .withProperty("issuer.payment.otp.max-attempts", "3");
        Arrays.fill(key, (byte) 0);
        OtpDeliveryService delivery = (recipient, paymentId, code, expiry) -> {
            assertThat(recipient).isEqualTo(holder);
            assertThat(paymentId).isEqualTo(payment.getId());
            assertThat(expiry).isEqualTo(now.plusSeconds(180));
            assertThat(code.length).isEqualTo(6);
            for (char digit : code) {
                assertThat(digit >= '0' && digit <= '9').isTrue();
            }
            System.arraycopy(code, 0, delivered, 0, code.length);
        };
        otp = new PaymentOtpService(challenges, Optional.of(delivery), environment);
        otp.issue(payment, holder, now);
    }

    @org.junit.jupiter.api.AfterEach
    void clearCode() {
        Arrays.fill(delivered, '\0');
    }

    @Test
    void generatedCodeWorksOnceBeforeExpiry() {
        assertThat(otp.check(payment, delivered, now.plusSeconds(179))).isEqualTo(OtpChallengeStatus.VERIFIED);
        assertThatThrownBy(() -> otp.check(payment, delivered, now.plusSeconds(179)))
                .isInstanceOf(PaymentOtpService.Conflict.class);
        verify(challenges).saveAndFlush(any());
    }

    @Test
    void expiryIsInclusiveEvenForTheCorrectCode() {
        assertThat(otp.check(payment, delivered, now.plusSeconds(180))).isEqualTo(OtpChallengeStatus.EXPIRED);
    }

    @Test
    void thirdWrongAttemptExhaustsTheChallenge() {
        delivered[0] = delivered[0] == '0' ? '1' : '0';
        assertThat(otp.check(payment, delivered, now)).isEqualTo(OtpChallengeStatus.PENDING);
        assertThat(otp.check(payment, delivered, now)).isEqualTo(OtpChallengeStatus.PENDING);
        assertThat(otp.check(payment, delivered, now)).isEqualTo(OtpChallengeStatus.EXHAUSTED);
    }
}
