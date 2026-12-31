package ma.cartati.issuer.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import ma.cartati.issuer.card.entity.Card;
import ma.cartati.issuer.card.entity.CardLimitPolicy;
import ma.cartati.issuer.card.enums.CardStatus;
import ma.cartati.issuer.card.enums.CardType;
import ma.cartati.issuer.card.jwe.JweDecryptionService;
import ma.cartati.issuer.card.repository.CardRepository;
import ma.cartati.issuer.funding.entity.FundingSource;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.limit.repository.LimitUsageRepository;
import ma.cartati.issuer.payment.dto.request.AuthorizationRequest;
import ma.cartati.issuer.payment.enums.PaymentChannel;
import ma.cartati.issuer.payment.enums.PaymentDecisionReason;
import ma.cartati.issuer.payment.enums.PaymentStatus;
import ma.cartati.issuer.payment.repository.FundReservationRepository;
import ma.cartati.issuer.payment.repository.PaymentTransactionRepository;
import ma.cartati.issuer.payment.repository.ReversalRepository;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.ObjectProvider;

class PaymentAuthorizationServiceTests {
    @ParameterizedTest
    @CsvSource({
        "BLOCKED,false,50,100,100,CARD_BLOCKED",
        "ACTIVE,true,50,100,100,CARD_EXPIRED",
        "ACTIVE,false,49.99,100,100,INSUFFICIENT_FUNDS",
        "ACTIVE,false,50,49.99,100,LIMIT_EXCEEDED",
        "ACTIVE,false,50,100,49.99,LIMIT_EXCEEDED"
    })
    @SuppressWarnings("unchecked")
    void refusesWithoutReserving(CardStatus status, boolean expired, BigDecimal available,
                                  BigDecimal daily, BigDecimal monthly, PaymentDecisionReason reason) {
        var now = Instant.parse("2026-12-15T12:00:00Z");
        var cardId = UUID.randomUUID();
        var sourceId = UUID.randomUUID();
        var card = mock(Card.class);
        var policy = mock(CardLimitPolicy.class);
        when(card.getId()).thenReturn(cardId);
        when(card.getFundingSourceId()).thenReturn(sourceId);
        when(card.getPolicy()).thenReturn(policy);
        when(card.getStatus()).thenReturn(status);
        when(card.getType()).thenReturn(CardType.CLASSIC);
        when(card.isExpiredAt(now)).thenReturn(expired);
        when(policy.getDailyLimit()).thenReturn(daily);
        when(policy.getMonthlyLimit()).thenReturn(monthly);
        var source = mock(FundingSource.class);
        when(source.isActive()).thenReturn(true);
        when(source.getAvailableBalance()).thenReturn(available);
        var cards = mock(CardRepository.class);
        when(cards.findSourceId(cardId, null)).thenReturn(Optional.of(sourceId));
        when(cards.findById(cardId)).thenReturn(Optional.of(card));
        var sources = mock(FundingSourceRepository.class);
        when(sources.findByIdForUpdate(sourceId)).thenReturn(Optional.of(source));
        var payments = mock(PaymentTransactionRepository.class);
        when(payments.save(any())).thenAnswer(call -> call.getArgument(0));
        var holds = mock(FundReservationRepository.class);
        var usages = mock(LimitUsageRepository.class);
        ObjectProvider<JweDecryptionService> provider = mock(ObjectProvider.class);
        var verifier = mock(JweDecryptionService.class);
        when(provider.getObject()).thenReturn(verifier);
        when(verifier.verifyCard("test", "key", "12345678", "1234")).thenReturn(Optional.of(cardId));
        var idempotency = mock(IdempotencyService.class);
        when(idempotency.executeSerializedInCurrentTransaction(any(), any()))
                .thenAnswer(call -> call.getArgument(1, Supplier.class).get());
        var service = new PaymentAuthorizationService(provider, cards, sources, payments,
                mock(ReversalRepository.class), usages, holds, idempotency,
                new ObjectMapper(), Clock.fixed(now, ZoneOffset.UTC), mock(PaymentOtpService.class));
        var input = new AuthorizationRequest("test-payment", 5000, "MAD", "shop", PaymentChannel.TERMINAL,
                "12345678", "1234", "test", "key", null);
        var result = service.authorize(input, "test-switch", "test-request-key-1",
                (period, instant) -> new PaymentAuthorizationService.Window(now, now.plusSeconds(60)));
        assertThat(result.status()).isEqualTo(PaymentStatus.REFUSEE);
        assertThat(result.reason()).isEqualTo(reason);
        assertThat(result.authorizationCode()).isNull();
        verify(payments).save(argThat(payment -> payment.getStatus() == PaymentStatus.REFUSEE
                && payment.getDecisionReason() == reason && "test-payment".equals(payment.getTransactionId())));
        verify(source, never()).reserve(any());
        verify(usages, never()).save(any());
        verifyNoInteractions(holds);
    }
}
