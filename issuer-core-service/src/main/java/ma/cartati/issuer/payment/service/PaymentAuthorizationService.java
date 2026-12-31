package ma.cartati.issuer.payment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ma.cartati.issuer.card.entity.Card;
import ma.cartati.issuer.card.entity.VirtualCard;
import ma.cartati.issuer.card.enums.CardStatus;
import ma.cartati.issuer.card.enums.CardType;
import ma.cartati.issuer.card.jwe.JweDecryptionService;
import ma.cartati.issuer.card.repository.CardRepository;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import ma.cartati.issuer.funding.entity.FundingSource;
import ma.cartati.issuer.payment.dto.request.OtpRequest;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.limit.entity.LimitUsage;
import ma.cartati.issuer.limit.enums.LimitPeriod;
import ma.cartati.issuer.limit.repository.LimitUsageRepository;
import ma.cartati.issuer.payment.dto.request.AuthorizationRequest;
import ma.cartati.issuer.payment.dto.response.DecisionResponse;
import ma.cartati.issuer.payment.entity.FundReservation;
import ma.cartati.issuer.payment.entity.PaymentTransaction;
import ma.cartati.issuer.payment.enums.PaymentChannel;
import ma.cartati.issuer.payment.enums.PaymentDecisionReason;
import ma.cartati.issuer.payment.enums.PaymentStatus;
import ma.cartati.issuer.payment.repository.FundReservationRepository;
import ma.cartati.issuer.payment.repository.PaymentTransactionRepository;
import ma.cartati.issuer.payment.repository.ReversalRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentAuthorizationService {
    private final ObjectProvider<JweDecryptionService> verification;
    private final CardRepository cards;
    private final FundingSourceRepository sources;
    private final PaymentTransactionRepository payments;
    private final ReversalRepository reversals;
    private final LimitUsageRepository usages;
    private final FundReservationRepository reservations;
    private final IdempotencyService idempotency;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final PaymentOtpService otp;

    public PaymentAuthorizationService(ObjectProvider<JweDecryptionService> verification, CardRepository cards,
            FundingSourceRepository sources, PaymentTransactionRepository payments, ReversalRepository reversals,
            LimitUsageRepository usages, FundReservationRepository reservations, IdempotencyService idempotency,
            ObjectMapper mapper, @Qualifier("bankAccountClock") Clock clock, PaymentOtpService otp) {
        this.verification = verification;
        this.cards = cards;
        this.sources = sources;
        this.payments = payments;
        this.reversals = reversals;
        this.usages = usages;
        this.reservations = reservations;
        this.idempotency = idempotency;
        this.mapper = mapper;
        this.clock = clock;
        this.otp = otp;
    }

    /** Internal only. The caller authenticates the switch and supplies the bank's business calendar. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public DecisionResponse authorize(AuthorizationRequest input, String switchId, String key, BusinessCalendar calendar) {
        if (switchId == null || switchId.isBlank() || input.amount() <= 0 || input.currency() == null) {
            throw new IllegalArgumentException("Invalid authorization context");
        }
        UUID cardId = resolveCard(input);
        // Only the verified internal identifier represents the instrument. Never serialize the incoming DTO.
        String canonical = json(List.of(input.transactionId(), input.amount(), input.currency(),
                input.merchantId(), input.channel().name(), cardId.toString()));
        var request = new IdempotencyService.Request(switchId, "PAYMENT_AUTHORIZATION", "payments",
                key, canonical, clock.instant());
        var result = idempotency.executeSerializedInCurrentTransaction(request, () -> {
            // Lock order: idempotency scope, external transaction, then funding source.
            payments.lockTransactionId(input.transactionId());
            var existing = payments.findByTransactionId(input.transactionId());
            if (existing.isPresent()) {
                return replay(existing.get(), input, cardId, switchId);
            }
            var reversal = reversals.findByTransactionId(input.transactionId());
            if (reversal.isPresent()) {
                var cancelled = new DecisionResponse(input.transactionId(), PaymentStatus.ANNULEE,
                        reversal.get().getReason(), null);
                return new IdempotencyService.Response(200, json(cancelled));
            }
            return new IdempotencyService.Response(200, json(decide(input, cardId, calendar)));
        });
        return readDecision(result);
    }

    private DecisionResponse readDecision(IdempotencyService.Response result) {
        try {
            return mapper.readValue(result.snapshot(), DecisionResponse.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Invalid authorization snapshot");
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public DecisionResponse confirmOtp(String transactionId, OtpRequest input, String switchId, String key,
                                       BusinessCalendar calendar) {
        try (input) {
            if (transactionId == null || transactionId.isBlank() || switchId == null || switchId.isBlank()) {
                throw new IllegalArgumentException("Invalid confirmation context");
            }
            // A new user entry requires a new key. Never include the OTP in the canonical request.
            var request = new IdempotencyService.Request(switchId, "PAYMENT_OTP", "payments",
                    key, json(List.of(transactionId)), clock.instant());
            return readDecision(idempotency.executeSerializedInCurrentTransaction(request, () -> {
                payments.lockTransactionId(transactionId);
                var payment = payments.findByTransactionId(transactionId).orElseThrow(PaymentNotFound::new);
                if (payment.getChannel() != PaymentChannel.ONLINE || !payment.isPending()
                        || payment.getDecisionReason() != PaymentDecisionReason.OTP_REQUIRED
                        || reversals.findByTransactionId(transactionId).isPresent()) {
                    throw new PaymentOtpService.Conflict();
                }
                var source = sources.findByIdForUpdate(payment.getFundingSourceId())
                        .orElseThrow(() -> new IllegalStateException("Missing funding source"));
                var card = cards.findById(payment.getCardId()).orElseThrow(InstrumentUnavailable::new);
                if (!payment.getFundingSourceId().equals(card.getFundingSourceId())) {
                    throw new IllegalStateException("Card funding source changed");
                }
                Instant now = clock.instant();
                var decision = switch (otp.check(payment, input.otp(), now)) {
                    case VERIFIED -> evaluate(payment, card, source, calendar, now, true);
                    case EXPIRED, EXHAUSTED -> refuse(payment, PaymentDecisionReason.INVALID_OTP);
                    case PENDING -> DecisionResponse.from(payment);
                    default -> throw new PaymentOtpService.Conflict();
                };
                return new IdempotencyService.Response(200, json(decision));
            }));
        }
    }

    public static final class PaymentNotFound extends RuntimeException {}

    private UUID resolveCard(AuthorizationRequest input) {
        if (input.channel() == PaymentChannel.MOBILE_WALLET) {
            String reference = input.cardReference();
            if (reference == null || reference.length() != 36 || input.encryptedCardData() != null
                    || input.bin() != null || input.last4() != null || input.encryptionKeyId() != null) {
                throw new IllegalArgumentException("Invalid wallet instrument");
            }
            UUID id;
            try {
                id = UUID.fromString(reference);
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException("Invalid wallet instrument");
            }
            if (!id.toString().equalsIgnoreCase(reference)) {
                throw new IllegalArgumentException("Invalid wallet instrument");
            }
            return payments.findWalletCardId(id).orElseThrow(InstrumentUnavailable::new);
        }
        if (input.channel() == null || input.cardReference() != null || input.encryptedCardData() == null) {
            throw new IllegalArgumentException("Card envelope required");
        }
        return verification.getObject().verifyCard(input.encryptedCardData(), input.encryptionKeyId(),
                input.bin(), input.last4()).orElseThrow(InstrumentUnavailable::new);
    }

    private IdempotencyService.Response replay(PaymentTransaction original, AuthorizationRequest input,
                                                UUID cardId, String switchId) {
        if (!cardId.equals(original.getCardId()) || original.getChannel() != input.channel()
                || !original.getMerchantId().equals(input.merchantId())
                || !original.getCurrency().equals(input.currency())
                || original.getAmount().compareTo(BigDecimal.valueOf(input.amount(), 2)) != 0) {
            throw new IdempotencyService.IdempotencyConflictException();
        }
        // Later OTP, capture or cancellation must never change the initial reply.
        String snapshot = payments.findAuthorizationSnapshot(switchId, input.transactionId())
                .orElseThrow(IdempotencyService.IdempotencyConflictException::new);
        return new IdempotencyService.Response(200, snapshot);
    }

    private DecisionResponse decide(AuthorizationRequest input, UUID cardId, BusinessCalendar calendar) {
        if (!"MAD".equals(input.currency())) {
            throw new IllegalArgumentException("Unsupported payment currency");
        }
        UUID sourceId = cards.findSourceId(cardId, null).orElseThrow(InstrumentUnavailable::new);
        var source = sources.findByIdForUpdate(sourceId)
                .orElseThrow(() -> new IllegalStateException("Missing funding source"));
        var card = cards.findById(cardId).orElseThrow(InstrumentUnavailable::new);
        if (!sourceId.equals(card.getFundingSourceId())) {
            throw new IllegalStateException("Card funding source changed");
        }
        Instant now = clock.instant();
        BigDecimal amount = BigDecimal.valueOf(input.amount(), 2);
        var payment = new PaymentTransaction(input.transactionId(), amount, input.currency(), input.channel(),
                input.merchantId(), now);
        payment.associateCard(card);
        return evaluate(payment, card, source, calendar, now, false);
    }

    private DecisionResponse evaluate(PaymentTransaction payment, Card card, FundingSource source,
                                      BusinessCalendar calendar, Instant now, boolean otpVerified) {
        BigDecimal amount = payment.getAmount();
        if (card.getStatus() == CardStatus.CLOSED) {
            throw new InstrumentUnavailable();
        }
        if (card.getStatus() == CardStatus.USED) {
            return refuse(payment, PaymentDecisionReason.CARD_ALREADY_USED);
        }
        if (card.getStatus() == CardStatus.BLOCKED) {
            return refuse(payment, PaymentDecisionReason.CARD_BLOCKED);
        }
        if (card.isExpiredAt(now)) {
            return refuse(payment, PaymentDecisionReason.CARD_EXPIRED);
        }
        if (card.getStatus() != CardStatus.ACTIVE || !source.isActive()) {
            throw new UnsupportedOperationException("Unresolved card or funding policy");
        }
        if (card.getType() == CardType.VIRTUAL) {
            var refusal = virtualRefusal((VirtualCard) card, payment);
            if (refusal != null) {
                return refuse(payment, refusal);
            }
        }
        if (source.getAvailableBalance().compareTo(amount) < 0) {
            return refuse(payment, PaymentDecisionReason.INSUFFICIENT_FUNDS);
        }
        var daily = usage(card, LimitPeriod.DAILY, calendar.window(LimitPeriod.DAILY, now), now);
        var monthly = usage(card, LimitPeriod.MONTHLY, calendar.window(LimitPeriod.MONTHLY, now), now);
        if (daily.getUsed().add(amount).compareTo(card.getPolicy().getDailyLimit()) > 0
                || monthly.getUsed().add(amount).compareTo(card.getPolicy().getMonthlyLimit()) > 0) {
            return refuse(payment, PaymentDecisionReason.LIMIT_EXCEEDED);
        }
        if (payment.getChannel() == PaymentChannel.ONLINE && !otpVerified) {
            payment.requireOtp();
            var pending = payments.save(payment);
            otp.issue(pending, card.getHolderId(), now);
            return DecisionResponse.from(pending);
        }

        source.reserve(amount);
        daily.reserve(card, amount, now);
        monthly.reserve(card, amount, now);
        usages.save(daily);
        usages.save(monthly);
        payment.authorize(UUID.randomUUID().toString(), now);
        var saved = payments.save(payment);
        reservations.save(new FundReservation(saved, null));
        return DecisionResponse.from(saved);
    }

    public static final class InstrumentUnavailable extends RuntimeException {}

    public static final class SingleUseConflict extends RuntimeException {
        public SingleUseConflict() {
            super("Single-use card already reserved or consumed");
        }
    }

    /** Called under the account lock. A virtual budget spans all business periods. */
    private PaymentDecisionReason virtualRefusal(VirtualCard card, PaymentTransaction payment) {
        if (card.isSingleUse() && (reservations.countUnreleasedForCard(card.getId()) > 0
                || payments.existsByCardIdAndStatusIn(card.getId(),
                        List.of(PaymentStatus.AUTORISEE, PaymentStatus.CAPTUREE, PaymentStatus.REMBOURSEE)))) {
            throw new SingleUseConflict();
        }
        if (!card.permitsMerchant(payment.getMerchantId())) {
            return PaymentDecisionReason.MERCHANT_NOT_ALLOWED;
        }
        var committed = payments.committedVirtualBudget(card.getId());
        if (committed.add(payment.getAmount()).compareTo(card.getMaxAmount()) > 0) {
            // The cardholder's budget is distinct from the bank's daily and monthly limits.
            return PaymentDecisionReason.VIRTUAL_BUDGET_EXCEEDED;
        }
        return null;
    }

    private DecisionResponse refuse(PaymentTransaction payment, PaymentDecisionReason reason) {
        payment.refuse(reason);
        return DecisionResponse.from(payments.save(payment));
    }

    private LimitUsage usage(Card card, LimitPeriod period, Window window, Instant now) {
        if (now.isBefore(window.start()) || !now.isBefore(window.end())) {
            throw new IllegalArgumentException("Invalid business period");
        }
        var usage = usages.findByCardIdAndPeriodTypeAndPeriodStart(card.getId(), period, window.start())
                .orElseGet(() -> new LimitUsage(card, period, window.start(), window.end(), now));
        if (!usage.getPeriodEnd().equals(window.end())) {
            throw new IllegalStateException("Inconsistent business period");
        }
        return usage;
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Authorization serialization failed");
        }
    }

    public interface BusinessCalendar {
        Window window(LimitPeriod period, Instant now);
    }

    public record Window(Instant start, Instant end) {}
}
