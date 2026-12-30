package ma.cartati.issuer.payment.repository;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;
import ma.cartati.issuer.IsolatedH2IntegrationTest;
import ma.cartati.issuer.account.entity.BankAccount;
import ma.cartati.issuer.card.entity.ClassicCard;
import ma.cartati.issuer.card.enums.CardType;
import ma.cartati.issuer.card.repository.CardLimitPolicyRepository;
import ma.cartati.issuer.ledger.entity.LedgerEntry;
import ma.cartati.issuer.ledger.enums.LedgerDirection;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;
import ma.cartati.issuer.limit.dto.response.LimitUsageResponse;
import ma.cartati.issuer.limit.entity.LimitUsage;
import ma.cartati.issuer.limit.enums.LimitPeriod;
import ma.cartati.issuer.limit.repository.LimitUsageRepository;
import ma.cartati.issuer.payment.entity.*;
import ma.cartati.issuer.payment.enums.ReservationStatus;
import ma.cartati.issuer.payment.enums.PaymentChannel;
import ma.cartati.issuer.payment.enums.PaymentDecisionReason;
import ma.cartati.issuer.payment.enums.PaymentStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;

@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
class PaymentTransactionRepositoryTests extends IsolatedH2IntegrationTest {
    private static final Instant NOW = Instant.parse("2026-12-30T10:00:00Z");

    @Autowired private FundReservationRepository reservations;
    @Autowired private RefundRepository refunds;
    @Autowired private ReversalRepository reversals;
    @Autowired private LimitUsageRepository usages;
    @Autowired private EntityManager entities;
    @Autowired private PaymentTransactionRepository payments;
    @Autowired private CardLimitPolicyRepository policies;

    @Test
    void reloadsRefusalWithoutInstrument() {
        var payment = payments.save(new PaymentTransaction("Tx-A", new BigDecimal("12.25"), "MAD", PaymentChannel.ONLINE, "shop", NOW));
        entities.flush();
        Long version = payment.getVersion();
        payment.refuse(PaymentDecisionReason.CARD_EXPIRED);
        entities.flush();
        entities.clear();
        var stored = payments.findById(payment.getId()).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(PaymentStatus.REFUSEE);
        assertThat(stored.getDecisionReason()).isEqualTo(PaymentDecisionReason.CARD_EXPIRED);
        assertThat(stored.getVersion()).isGreaterThan(version);
        assertThat(stored.getAmount()).isEqualByComparingTo("12.25");
        assertThat(stored.getCardId()).isNull();
        assertThat(stored.getCreatedAt()).isEqualTo(NOW);
        assertThat(payments.findByTransactionId("Tx-A")).contains(stored);
        assertThat(payments.findByTransactionId("missing")).isEmpty();
    }

    @Test
    void projectsSourcePagesHistoryAndPersistsCaptureReference() {
        var account = new BankAccount(UUID.randomUUID(), "CPT-000000000001", UUID.randomUUID(), NOW);
        entities.persist(account);
        var policy = policies.findByTypeAndIdentificationLevelAndRevision(CardType.CLASSIC, null, 1).orElseThrow();
        var card = new ClassicCard(account, "1234", NOW, LocalDate.of(2030, 1, 1), policy);
        entities.persist(card);
        var first = new PaymentTransaction("Tx-B", BigDecimal.ONE, "MAD", PaymentChannel.ONLINE, "shop", NOW);
        first.associateCard(card);
        first.authorize("test-approval", NOW);
        payments.save(first);
        var reservation = reservations.save(new FundReservation(first, null));
        var usage = new LimitUsage(card, LimitPeriod.DAILY, NOW, NOW.plusSeconds(86400), NOW);
        usage.reserve(card, BigDecimal.ONE, NOW);
        usages.save(usage);
        var second = new PaymentTransaction("Tx-C", BigDecimal.ONE, "MAD", PaymentChannel.TERMINAL, "shop", NOW.plusSeconds(1));
        second.associateCard(card);
        payments.save(second);
        entities.flush();
        entities.clear();
        assertThat(payments.findFundingSourceIdByTransactionId("Tx-B")).contains(account.getId());
        assertThat(payments.existsByFundingSourceIdAndStatusIn(account.getId(), Set.of(PaymentStatus.AUTORISEE))).isTrue();
        assertThat(payments.existsByCardIdAndStatusIn(card.getId(), Set.of(PaymentStatus.EN_ATTENTE))).isTrue();
        var page = payments.findByCardIdOrderByCreatedAtDescIdDesc(card.getId(), PageRequest.of(0, 1));
        assertThat(page.getTotalElements()).isEqualTo(2);
        assertThat(page.getContent().getFirst().getId()).isEqualTo(second.getId());
        var capture = new LedgerEntry(account.getId(), "test-op", "Tx-B", BigDecimal.ONE, "MAD",
                LedgerDirection.DEBIT, LedgerEntryType.CAPTURE, null, NOW);
        entities.persist(capture);
        entities.flush();
        var original = payments.findById(first.getId()).orElseThrow();
        original.markCaptured(capture);
        var held = reservations.findByPaymentTransactionId(original.getId()).orElseThrow();
        held.settle(original);
        assertThat(held.getId()).isEqualTo(reservation.getId());
        var counter = usages.findByCardIdAndPeriodTypeAndPeriodStart(card.getId(), LimitPeriod.DAILY, NOW).orElseThrow();
        counter.capture(BigDecimal.ONE, NOW);
        var credit = new LedgerEntry(account.getId(), "refund", "Tx-B", new BigDecimal("0.50"), "MAD",
                LedgerDirection.CREDIT, LedgerEntryType.REFUND, capture.getId(), NOW);
        entities.persist(credit);
        entities.flush();
        refunds.save(new Refund(original, credit));
        var cancelled = payments.findById(second.getId()).orElseThrow();
        cancelled.markCancelled(PaymentDecisionReason.MERCHANT_CANCELLATION, NOW.plusSeconds(2));
        reversals.save(new Reversal(cancelled, null, "cancel"));
        entities.flush();
        entities.clear();
        assertThat(reservations.findByPaymentTransactionId(first.getId()).orElseThrow().getStatus())
                .isEqualTo(ReservationStatus.CAPTURED);
        assertThat(refunds.findByPaymentTransactionIdAndRefundId(first.getId(), "refund").orElseThrow()
                .getLedgerEntryId()).isEqualTo(credit.getId());
        assertThat(reversals.findByTransactionId("Tx-C").orElseThrow().getPaymentTransactionId()).isEqualTo(second.getId());
        var savedUsage = usages.findByCardIdAndPeriodTypeAndPeriodStart(card.getId(), LimitPeriod.DAILY, NOW).orElseThrow();
        assertThat(savedUsage.getReservedAmount()).isEqualByComparingTo("0");
        assertThat(LimitUsageResponse.from(policy, savedUsage.getUsed(), BigDecimal.ONE).dailyUsed()).isEqualTo(100);
        var stored = payments.findById(first.getId()).orElseThrow();
        assertThat(stored.getAuthorizationCode()).isEqualTo("test-approval");
        assertThat(stored.getCaptureLedgerEntryId()).isEqualTo(capture.getId());
        assertThat(stored.getStatus()).isEqualTo(PaymentStatus.CAPTUREE);
        assertThat(payments.existsByCardIdAndStatusIn(card.getId(), Set.of(PaymentStatus.AUTORISEE))).isFalse();
    }
}
