package ma.cartati.issuer.payment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;
import ma.cartati.issuer.ledger.service.LedgerEntryService;
import ma.cartati.issuer.limit.enums.LimitPeriod;
import ma.cartati.issuer.limit.repository.LimitUsageRepository;
import ma.cartati.issuer.payment.dto.request.CaptureRequest;
import ma.cartati.issuer.payment.dto.response.DecisionResponse;
import ma.cartati.issuer.payment.enums.ReservationStatus;
import ma.cartati.issuer.payment.repository.FundReservationRepository;
import ma.cartati.issuer.payment.repository.PaymentTransactionRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentCaptureService {
    private final PaymentTransactionRepository payments;
    private final FundingSourceRepository sources;
    private final FundReservationRepository reservations;
    private final LimitUsageRepository usages;
    private final LedgerEntryService ledger;
    private final IdempotencyService idempotency;
    private final ObjectMapper mapper;
    private final Clock clock;

    public PaymentCaptureService(PaymentTransactionRepository payments, FundingSourceRepository sources,
            FundReservationRepository reservations, LimitUsageRepository usages, LedgerEntryService ledger,
            IdempotencyService idempotency, ObjectMapper mapper, @Qualifier("bankAccountClock") Clock clock) {
        this.payments = payments;
        this.sources = sources;
        this.reservations = reservations;
        this.usages = usages;
        this.ledger = ledger;
        this.idempotency = idempotency;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public DecisionResponse capture(String transactionId, CaptureRequest input, String switchId, String key,
                                    PaymentAuthorizationService.BusinessCalendar calendar) {
        if (transactionId == null || transactionId.isBlank() || input.operationId() == null
                || input.operationId().isBlank() || input.amount() <= 0 || input.currency() == null
                || input.currency().length() != 3 || switchId == null || switchId.isBlank()) {
            throw new IllegalArgumentException("Invalid capture context");
        }
        String canonical = json(List.of(transactionId, input.operationId(), input.amount(), input.currency()));
        var request = new IdempotencyService.Request(switchId, "PAYMENT_CAPTURE", "payments",
                key, canonical, clock.instant());
        var result = idempotency.executeSerializedInCurrentTransaction(request, () -> {
            payments.lockTransactionId(transactionId);
            var payment = payments.findByTransactionId(transactionId)
                    .orElseThrow(PaymentAuthorizationService.PaymentNotFound::new);
            var amount = payment.getAmount();
            if (!payment.isAuthorized() || !payment.getCurrency().equals(input.currency())
                    || amount.compareTo(BigDecimal.valueOf(input.amount(), 2)) != 0) {
                throw new Conflict();
            }
            var source = sources.findByIdForUpdate(payment.getFundingSourceId())
                    .orElseThrow(() -> new IllegalStateException("Missing funding source"));
            var hold = reservations.findByPaymentTransactionId(payment.getId())
                    .orElseThrow(() -> new IllegalStateException("Missing reservation"));
            if (hold.getStatus() != ReservationStatus.ACTIVE || !source.getId().equals(hold.getFundingSourceId())
                    || amount.compareTo(hold.getAmount()) != 0) {
                throw new IllegalStateException("Inconsistent reservation");
            }
            var now = clock.instant();
            source.capture(amount);
            var debit = ledger.record(source, input.operationId(), transactionId, amount,
                    LedgerEntryType.CAPTURE, null, now);
            payment.markCaptured(debit);
            hold.settle(payment);
            for (var period : LimitPeriod.values()) {
                var start = calendar.window(period, payment.getAuthorizedAt()).start();
                usages.findByCardIdAndPeriodTypeAndPeriodStart(payment.getCardId(), period, start)
                        .orElseThrow(() -> new IllegalStateException("Missing reserved limit usage"))
                        .capture(amount, now);
            }
            return new IdempotencyService.Response(200, json(DecisionResponse.from(payment)));
        });
        try {
            return mapper.readValue(result.snapshot(), DecisionResponse.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Invalid capture snapshot");
        }
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot serialize capture");
        }
    }

    public static final class Conflict extends RuntimeException {}
}
