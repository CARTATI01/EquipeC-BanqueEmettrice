package ma.cartati.issuer.payment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.List;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.payment.dto.request.ReversalRequest;
import ma.cartati.issuer.payment.dto.response.DecisionResponse;
import ma.cartati.issuer.payment.entity.OtpChallenge;
import ma.cartati.issuer.payment.entity.Reversal;
import ma.cartati.issuer.payment.enums.PaymentStatus;
import ma.cartati.issuer.payment.repository.FundReservationRepository;
import ma.cartati.issuer.payment.repository.OtpChallengeRepository;
import ma.cartati.issuer.payment.repository.PaymentTransactionRepository;
import ma.cartati.issuer.payment.repository.ReversalRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentReversalService {
    private final PaymentTransactionRepository payments;
    private final ReversalRepository reversals;
    private final FundReservationRepository reservations;
    private final FundReservationService holds;
    private final OtpChallengeRepository challenges;
    private final IdempotencyService idempotency;
    private final ObjectMapper mapper;
    private final Clock clock;

    public PaymentReversalService(PaymentTransactionRepository payments, ReversalRepository reversals,
            FundReservationRepository reservations, FundReservationService holds, OtpChallengeRepository challenges,
            IdempotencyService idempotency, ObjectMapper mapper, @Qualifier("bankAccountClock") Clock clock) {
        this.payments = payments;
        this.reversals = reversals;
        this.reservations = reservations;
        this.holds = holds;
        this.challenges = challenges;
        this.idempotency = idempotency;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public DecisionResponse reverse(String transactionId, ReversalRequest input, String switchId, String key,
                                    PaymentAuthorizationService.BusinessCalendar calendar) {
        if (transactionId == null || transactionId.isBlank() || switchId == null || switchId.isBlank()
                || input.operationId() == null || input.operationId().isBlank()
                || input.reason() == null || !input.reason().isCancellation()) {
            throw new IllegalArgumentException("Invalid reversal context");
        }
        String canonical = json(List.of(transactionId, input.operationId(), input.reason().name()));
        var request = new IdempotencyService.Request(switchId, "PAYMENT_REVERSAL", "payments",
                key, canonical, clock.instant());
        var result = idempotency.executeSerializedInCurrentTransaction(request, () -> {
            payments.lockTransactionId(transactionId);
            var previous = reversals.findByTransactionId(transactionId);
            if (previous.isPresent()) {
                var record = previous.get();
                if (!record.getOperationId().equals(input.operationId()) || record.getReason() != input.reason()) {
                    throw new Conflict();
                }
            } else {
                reversals.save(cancel(transactionId, input, calendar));
            }
            var decision = new DecisionResponse(transactionId, PaymentStatus.ANNULEE, input.reason(), null);
            return new IdempotencyService.Response(200, json(decision));
        });
        try {
            return mapper.readValue(result.snapshot(), DecisionResponse.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Invalid reversal snapshot");
        }
    }

    private Reversal cancel(String transactionId, ReversalRequest input,
                            PaymentAuthorizationService.BusinessCalendar calendar) {
        var existing = payments.findByTransactionId(transactionId);
        if (existing.isEmpty()) {
            return Reversal.early(transactionId, input.operationId(), input.reason(), clock.instant());
        }
        var payment = existing.get();
        if (payment.isPending()) {
            challenges.findByPaymentTransactionId(payment.getId()).ifPresent(OtpChallenge::invalidate);
            payment.markCancelled(input.reason(), clock.instant());
            return new Reversal(payment, null, input.operationId());
        }
        if (!payment.isAuthorized()) {
            throw new Conflict();
        }
        holds.releaseForCancellation(transactionId, input.reason(), calendar);
        var hold = reservations.findByPaymentTransactionId(payment.getId())
                .orElseThrow(() -> new IllegalStateException("Missing released reservation"));
        return new Reversal(payment, hold, input.operationId());
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot serialize reversal");
        }
    }

    public static final class Conflict extends RuntimeException {}
}
