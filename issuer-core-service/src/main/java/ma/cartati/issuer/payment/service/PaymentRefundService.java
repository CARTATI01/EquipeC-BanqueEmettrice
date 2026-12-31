package ma.cartati.issuer.payment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;
import ma.cartati.issuer.ledger.repository.LedgerEntryRepository;
import ma.cartati.issuer.ledger.service.LedgerEntryService;
import ma.cartati.issuer.payment.dto.request.RefundRequest;
import ma.cartati.issuer.payment.dto.response.DecisionResponse;
import ma.cartati.issuer.payment.entity.Refund;
import ma.cartati.issuer.payment.enums.PaymentStatus;
import ma.cartati.issuer.payment.repository.PaymentTransactionRepository;
import ma.cartati.issuer.payment.repository.RefundRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentRefundService {
    private final PaymentTransactionRepository payments;
    private final RefundRepository refunds;
    private final FundingSourceRepository sources;
    private final LedgerEntryRepository entries;
    private final LedgerEntryService ledger;
    private final IdempotencyService idempotency;
    private final ObjectMapper mapper;
    private final Clock clock;

    public PaymentRefundService(PaymentTransactionRepository payments, RefundRepository refunds,
            FundingSourceRepository sources, LedgerEntryRepository entries, LedgerEntryService ledger,
            IdempotencyService idempotency, ObjectMapper mapper, @Qualifier("bankAccountClock") Clock clock) {
        this.payments = payments;
        this.refunds = refunds;
        this.sources = sources;
        this.entries = entries;
        this.ledger = ledger;
        this.idempotency = idempotency;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public DecisionResponse refund(String transactionId, RefundRequest input, String switchId, String key) {
        if (transactionId == null || transactionId.isBlank() || switchId == null || switchId.isBlank()
                || input.refundId() == null || input.refundId().isBlank() || input.amount() <= 0
                || input.currency() == null || input.currency().length() != 3) {
            throw new IllegalArgumentException("Invalid refund context");
        }
        String canonical = json(List.of(transactionId, input.refundId(), input.amount(), input.currency()));
        var request = new IdempotencyService.Request(switchId, "PAYMENT_REFUND", "payments",
                key, canonical, clock.instant());
        var result = idempotency.executeSerializedInCurrentTransaction(request, () -> {
            payments.lockTransactionId(transactionId);
            var payment = payments.findByTransactionId(transactionId)
                    .orElseThrow(PaymentAuthorizationService.PaymentNotFound::new);
            if (refunds.findByPaymentTransactionIdAndRefundId(payment.getId(), input.refundId()).isPresent()) {
                throw new IdempotencyService.IdempotencyConflictException();
            }
            if (payment.getStatus() != PaymentStatus.CAPTUREE || !payment.getCurrency().equals(input.currency())) {
                throw new Conflict();
            }
            var source = sources.findByIdForUpdate(payment.getFundingSourceId())
                    .orElseThrow(() -> new IllegalStateException("Missing funding source"));
            var amount = BigDecimal.valueOf(input.amount(), 2);
            var captureId = payment.getCaptureLedgerEntryId();
            var total = entries.refundedAmount(captureId).add(amount);
            if (!source.isActive() || total.compareTo(payment.getAmount()) > 0) {
                throw new Conflict();
            }
            source.credit(amount);
            var credit = ledger.record(source, input.refundId(), transactionId, amount,
                    LedgerEntryType.REFUND, captureId, clock.instant());
            refunds.save(new Refund(payment, credit));
            if (total.compareTo(payment.getAmount()) == 0) {
                payment.markFullyRefunded(total);
            }
            return new IdempotencyService.Response(200, json(DecisionResponse.from(payment)));
        });
        try {
            return mapper.readValue(result.snapshot(), DecisionResponse.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Invalid refund snapshot");
        }
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot serialize refund");
        }
    }

    public static final class Conflict extends RuntimeException {}
}
