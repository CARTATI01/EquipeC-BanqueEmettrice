package ma.cartati.issuer.payment.repository;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import ma.cartati.issuer.account.entity.BankAccount;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.card.recharge.RechargeRepository;
import ma.cartati.issuer.card.recharge.RechargeService;
import ma.cartati.issuer.identity.service.AuthenticatedIdentityContext;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import ma.cartati.issuer.limit.repository.LimitUsageRepository;
import ma.cartati.issuer.card.entity.Card;
import ma.cartati.issuer.card.entity.PrepaidBalance;
import ma.cartati.issuer.card.entity.PrepaidCard;
import ma.cartati.issuer.card.enums.IdentificationLevel;
import ma.cartati.issuer.limit.entity.LimitUsage;
import ma.cartati.issuer.card.entity.ClassicCard;
import ma.cartati.issuer.card.entity.VirtualCard;
import ma.cartati.issuer.card.enums.CardType;
import ma.cartati.issuer.card.jwe.JweDecryptionService;
import ma.cartati.issuer.card.repository.CardLimitPolicyRepository;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.limit.enums.LimitPeriod;
import ma.cartati.issuer.payment.dto.request.AuthorizationRequest;
import ma.cartati.issuer.payment.dto.request.OtpRequest;
import ma.cartati.issuer.payment.service.PaymentOtpService;
import ma.cartati.issuer.payment.service.FundReservationService;
import ma.cartati.issuer.payment.service.PaymentCaptureService;
import ma.cartati.issuer.payment.service.PaymentReversalService;
import ma.cartati.issuer.payment.dto.request.ReversalRequest;
import ma.cartati.issuer.payment.controller.PaymentReversalController;
import ma.cartati.issuer.payment.dto.request.CaptureRequest;
import ma.cartati.issuer.ledger.repository.LedgerEntryRepository;
import ma.cartati.issuer.ledger.service.LedgerEntryService;
import ma.cartati.issuer.payment.service.OtpDeliveryService;
import ma.cartati.issuer.payment.controller.PaymentAuthorizationController;
import ma.cartati.issuer.payment.service.PaymentBusinessCalendar;
import ma.cartati.issuer.payment.dto.response.DecisionResponse;
import ma.cartati.issuer.payment.service.PaymentAuthorizationService;
import ma.cartati.issuer.payment.entity.PaymentTransaction;
import ma.cartati.issuer.payment.entity.OtpChallenge;
import ma.cartati.issuer.payment.entity.Reversal;
import ma.cartati.issuer.payment.service.PaymentRefundService;
import ma.cartati.issuer.payment.dto.request.RefundRequest;
import ma.cartati.issuer.payment.enums.OtpChallengeStatus;
import ma.cartati.issuer.payment.enums.PaymentChannel;
import ma.cartati.issuer.payment.enums.PaymentDecisionReason;
import ma.cartati.issuer.payment.enums.PaymentStatus;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

@EnabledIfSystemProperty(named = "cfl33.postgres.tests", matches = "true")
@DataJpaTest(showSql = false)
@Import({PaymentAuthorizationService.class, PaymentOtpService.class, FundReservationService.class, IdempotencyService.class,
        PaymentCaptureService.class, PaymentReversalService.class, LedgerEntryService.class, LedgerEntryRepository.class,
        RechargeRepository.class, RechargeService.class, PaymentRefundService.class,
        PaymentTransactionPostgresTests.Configuration.class})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PaymentTransactionPostgresTests {
    private static final Instant NOW = Instant.parse("2026-12-15T12:00:00Z");

    @TestConfiguration
    static class Configuration {
        @Bean Clock bankAccountClock() {
            var clock = mock(Clock.class);
            when(clock.instant()).thenReturn(NOW);
            when(clock.getZone()).thenReturn(ZoneOffset.UTC);
            return clock;
        }
        @Bean AuditEventWriter audit() { return mock(AuditEventWriter.class); }
        @Bean AuthenticatedIdentityContext authentication() {
            var agent = new AuthenticatedIdentityContext.Actor(UUID.randomUUID(), "AGENT");
            return () -> Optional.of(agent);
        }
        @Bean ObjectMapper mapper() { return new ObjectMapper(); }
        @Bean JweDecryptionService verification() { return mock(JweDecryptionService.class); }
        @Bean TestDelivery delivery() { return new TestDelivery(); }
    }

    static class TestDelivery implements OtpDeliveryService {
        private OtpDeliveryService smtp;
        private char[] current;
        private int sent;
        private boolean fail;

        @Override
        public void send(UUID holderId, UUID paymentId, char[] code, Instant expiresAt) {
            if (smtp != null) {
                smtp.send(holderId, paymentId, code, expiresAt);
                return;
            }
            if (fail) {
                throw new IllegalStateException("Simulated delivery failure");
            }
            if (current != null) {
                java.util.Arrays.fill(current, '\0');
            }
            current = code.clone();
            sent++;
        }
    }

    @Autowired private TestDelivery delivery;
    @Autowired private RechargeService recharges;
    @Autowired private Clock bankAccountClock;

    @Autowired private PaymentAuthorizationService authorizations;
    @Autowired private FundReservationService holds;
    @Autowired private PaymentCaptureService captures;
    @Autowired private PaymentReversalService reversalService;
    @Autowired private PaymentRefundService refundService;
    @Autowired private JweDecryptionService verification;
    @Autowired private CardLimitPolicyRepository policies;
    @Autowired private FundReservationRepository reservations;
    @Autowired private FundingSourceRepository sources;
    @Autowired private LimitUsageRepository usages;

    private static final UUID AES = UUID.randomUUID();
    private static final UUID HMAC = UUID.randomUUID();

    // Synthetic metadata only. The isolated database enforces card coverage even with a mock verifier.
    private static synchronized void prepareCardFixture() {
        try (var connection = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword())) {
            var admin = new JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection, true));
            if (Boolean.TRUE.equals(admin.queryForObject("SELECT issuance_open FROM pan_rotation_state", Boolean.class))) {
                return;
            }
            UUID generation = UUID.randomUUID();
            admin.update("INSERT INTO pan_key_bindings VALUES (?, 'test', 'aes', ?), (?, 'test', 'hmac', ?)",
                    AES, new byte[32], HMAC, new byte[32]);
            admin.update("INSERT INTO pan_crypto_policy VALUES (TRUE, ?, ?, ?, NULL)", generation, AES, HMAC);
            admin.queryForList("SELECT pan_set_issuance(?, TRUE)", generation);
        } catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private UUID fundedCard() {
        return fundedCard(null, false, null, NOW.plusSeconds(3600));
    }

    private UUID fundedCard(BigDecimal budget, boolean singleUse, String merchant, Instant expiresAt) {
        prepareCardFixture();
        return transactions.execute(status -> {
            String number = "CPT-" + String.format("%012d", java.util.concurrent.ThreadLocalRandom.current()
                    .nextLong(1_000_000_000_000L));
            var account = new BankAccount(UUID.randomUUID(), number, UUID.randomUUID(), NOW);
            entities.persist(account);
            account.credit(new BigDecimal("1000.00"));
            var type = budget == null ? CardType.CLASSIC : CardType.VIRTUAL;
            var policy = policies.findByTypeAndIdentificationLevelAndRevision(type, null, 1).orElseThrow();
            var card = budget == null
                    ? new ClassicCard(account, "1234", NOW, LocalDate.of(2030, 1, 1), policy)
                    : new VirtualCard(account, account.getHolderId(), "1234", NOW.minusSeconds(60),
                            LocalDate.ofInstant(expiresAt, ZoneOffset.UTC), policy, expiresAt, budget, singleUse, merchant);
            persistTestCard(card);
            return account.getId();
        });
    }

    private void persistTestCard(Card card) {
        entities.persist(card);
        entities.flush();
        byte[] marker = new byte[32];
        new java.security.SecureRandom().nextBytes(marker);
        jdbc.update("INSERT INTO card_pan_protections VALUES (?, 1, ?, ?, ?)",
                card.getId(), AES.toString(), java.util.Arrays.copyOf(marker, 12), new byte[32]);
        jdbc.update("INSERT INTO card_pan_fingerprints VALUES (?, ?, ?, ?)",
                UUID.randomUUID(), card.getId(), HMAC.toString(), marker);
        when(verification.verifyCard("test-envelope", "test-key", "12345678", "1234"))
                .thenReturn(Optional.of(card.getId()));
    }

    private PrepaidCard prepaid(String provision) {
        return prepaid(provision, IdentificationLevel.ANONYMOUS);
    }

    private PrepaidCard prepaid(String provision, IdentificationLevel level) {
        prepareCardFixture();
        return transactions.execute(status -> {
            var balance = new PrepaidBalance(UUID.randomUUID());
            entities.persist(balance);
            balance.credit(new BigDecimal(provision));
            var policy = policies.findByTypeAndIdentificationLevelAndRevision(CardType.PREPAID, level, 1)
                    .orElseThrow();
            var card = new PrepaidCard(balance, level, "1234", NOW, LocalDate.of(2030, 1, 1), policy);
            persistTestCard(card);
            return card;
        });
    }

    @Test
    void prepaidReservesOnlyItsOwnProvisionAndLeavesBookedBalanceIntact() {
        var card = prepaid("250.00");
        var first = authorize("prepaid-ok", PaymentChannel.TERMINAL, 20000, "prepaid-authorization-1");
        assertThat(first.status()).isEqualTo(PaymentStatus.AUTORISEE);
        var second = authorize("prepaid-low", PaymentChannel.TERMINAL, 5001, "prepaid-authorization-2");
        assertThat(second.reason()).isEqualTo(PaymentDecisionReason.INSUFFICIENT_FUNDS);
        var payment = payments.findByTransactionId("prepaid-ok").orElseThrow();
        assertThat(payment.getFundingSourceId()).isEqualTo(card.getFundingSourceId());
        transactions.executeWithoutResult(status -> {
            var balance = entities.find(PrepaidBalance.class, card.getFundingSourceId());
            assertThat(balance.getBookedBalance()).isEqualByComparingTo("250.00");
            assertThat(balance.getReservedAmount()).isEqualByComparingTo("200.00");
            assertThat(balance.getAvailableBalance()).isEqualByComparingTo("50.00");
        });
    }

    @Test
    void prepaidVerifiedAndAnonymousCardsUseTheirOwnLimits() {
        var anonymous = prepaid("1000");
        assertThat(authorize("anonymous-limit", PaymentChannel.TERMINAL).reason())
                .isEqualTo(PaymentDecisionReason.LIMIT_EXCEEDED);
        assertSourceBalances(anonymous.getFundingSourceId(), "1000", "0", "1000");
        var verified = prepaid("1000", IdentificationLevel.VERIFIED);
        assertThat(authorize("verified-limit", PaymentChannel.TERMINAL).status()).isEqualTo(PaymentStatus.AUTORISEE);
        assertSourceBalances(verified.getFundingSourceId(), "1000", "600", "400");
        assertThat(capture("verified-limit").status()).isEqualTo(PaymentStatus.CAPTUREE);
        assertSourceBalances(verified.getFundingSourceId(), "400", "0", "400");
        assertThat(refund("verified-limit", "prepaid-credit", 60000).status()).isEqualTo(PaymentStatus.REMBOURSEE);
        assertSourceBalances(verified.getFundingSourceId(), "1000", "0", "1000");
    }

    @Test
    void concurrentRechargeAndPrepaidPaymentKeepBothEffects() throws Exception {
        var card = prepaid("250");
        var source = card.getFundingSourceId();
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var recharge = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return recharges.recharge(card.getId(), "cfl83-recharge", 10000, "MAD", "cfl83-recharge-key");
            });
            var payment = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return authorize("cfl83-prepaid", PaymentChannel.TERMINAL, 20000, "cfl83-prepaid-key");
            });
            assertThat(recharge.get(30, TimeUnit.SECONDS).fundingSourceId()).isEqualTo(source);
            assertThat(payment.get(30, TimeUnit.SECONDS).status()).isEqualTo(PaymentStatus.AUTORISEE);
        }
        assertSourceBalances(source, "350", "200", "150");
        assertThat(reverse("cfl83-prepaid", "cfl83-reversal-key").status()).isEqualTo(PaymentStatus.ANNULEE);
        assertSourceBalances(source, "350", "0", "350");
        assertThat(jdbc.queryForList("SELECT entry_type FROM ledger_entries WHERE funding_source_id=?",
                String.class, source)).containsExactly("RECHARGE");
    }

    @Test
    void prepaidDailyLimitIncludesActiveReservationsAndAcceptsExactBoundary() {
        var card = prepaid("1000");
        assertThat(authorize("daily-first", PaymentChannel.TERMINAL, 49999, "daily-authorization-1").status())
                .isEqualTo(PaymentStatus.AUTORISEE);
        assertThat(authorize("daily-over", PaymentChannel.TERMINAL, 2, "daily-authorization-2").reason())
                .isEqualTo(PaymentDecisionReason.LIMIT_EXCEEDED);
        assertThat(authorize("daily-exact", PaymentChannel.TERMINAL, 1, "daily-authorization-3").status())
                .isEqualTo(PaymentStatus.AUTORISEE);
        assertThat(jdbc.queryForList("SELECT reserved_amount FROM limit_usages WHERE card_id=?",
                BigDecimal.class, card.getId())).hasSize(2)
                .allSatisfy(value -> assertThat(value).isEqualByComparingTo("500"));
    }

    @Test
    void monthlyUsageCombinesEarlierCapturesAndCurrentReservations() {
        var card = prepaid("1000");
        transactions.executeWithoutResult(status -> {
            var start = Instant.parse("2026-12-01T00:00:00Z");
            var usage = new LimitUsage(card, LimitPeriod.MONTHLY, start,
                    Instant.parse("2027-01-01T00:00:00Z"), NOW);
            var captured = new BigDecimal("1900.00");
            usage.reserve(card, captured, NOW);
            usage.capture(captured, NOW);
            entities.persist(usage);
        });
        assertThat(authorize("month-exact", PaymentChannel.TERMINAL, 10000, "monthly-authorization-1").status())
                .isEqualTo(PaymentStatus.AUTORISEE);
        assertThat(authorize("month-over", PaymentChannel.TERMINAL, 1, "monthly-authorization-2").reason())
                .isEqualTo(PaymentDecisionReason.LIMIT_EXCEEDED);
        var refused = payments.findByTransactionId("month-over").orElseThrow();
        assertThat(reservations.findByPaymentTransactionId(refused.getId())).isEmpty();
        assertThat(jdbc.queryForList("SELECT reserved_amount FROM limit_usages WHERE card_id=?",
                BigDecimal.class, card.getId())).hasSize(2)
                .allSatisfy(value -> assertThat(value).isEqualByComparingTo("100"));
    }

    private DecisionResponse authorize(String id, PaymentChannel channel) {
        return authorize(id, channel, 60000, "test-authorization-" + id);
    }

    private DecisionResponse authorize(String id, PaymentChannel channel, long cents, String key) {
        var input = new AuthorizationRequest(id, cents, "MAD", "shop", channel, "12345678",
                "1234", "test-envelope", "test-key", null);
        return authorizations.authorize(input, "test-switch", key,
                (period, now) -> period == LimitPeriod.DAILY
                        ? new PaymentAuthorizationService.Window(NOW.minusSeconds(43200), NOW.plusSeconds(43200))
                        : new PaymentAuthorizationService.Window(Instant.parse("2026-12-01T00:00:00Z"),
                                Instant.parse("2027-01-01T00:00:00Z")));
    }

    @Test
    void virtualCardCountsPreviousAuthorizationsAndAllowsExactRemainingBudget() {
        UUID account = fundedCard(new BigDecimal("800"), false, "shop", NOW.plusSeconds(60));
        var first = authorize("virtual-first", PaymentChannel.TERMINAL);
        assertThat(first.authorizationCode()).isNotBlank();
        assertThat(payments.findByTransactionId("virtual-first").orElseThrow().getAuthorizationCode())
                .isEqualTo(first.authorizationCode());
        assertThat(authorize("virtual-first", PaymentChannel.TERMINAL)).isEqualTo(first);
        var rejected = authorize("virtual-over", PaymentChannel.TERMINAL, 20001, "virtual-over-key-1");
        assertThat(rejected.status()).isEqualTo(PaymentStatus.REFUSEE);
        assertThat(rejected.reason()).isEqualTo(PaymentDecisionReason.VIRTUAL_BUDGET_EXCEEDED);
        assertThat(authorize("virtual-over", PaymentChannel.TERMINAL, 20001, "virtual-over-key-1")).isEqualTo(rejected);
        assertThat(available(account)).isEqualByComparingTo("400");
        var last = authorize("virtual-last", PaymentChannel.TERMINAL, 20000, "virtual-last-key-1");
        assertThat(last.status()).isEqualTo(PaymentStatus.AUTORISEE);
        assertThat(last.authorizationCode()).isNotBlank().isNotEqualTo(first.authorizationCode());
        assertThat(available(account)).isEqualByComparingTo("200");
    }

    @Test
    void rejectsWrongMerchantBeforeOtpAndNeverReserves() {
        UUID account = fundedCard(new BigDecimal("800"), false, "other-shop", NOW.plusSeconds(60));
        int sent = delivery.sent;
        var refused = authorize("virtual-merchant", PaymentChannel.ONLINE);
        assertThat(refused.status()).isEqualTo(PaymentStatus.REFUSEE);
        assertThat(refused.reason()).isEqualTo(PaymentDecisionReason.MERCHANT_NOT_ALLOWED);
        assertThat(delivery.sent).isEqualTo(sent);
        var payment = payments.findByTransactionId("virtual-merchant").orElseThrow();
        assertThat(reservations.findByPaymentTransactionId(payment.getId())).isEmpty();
        assertThat(available(account)).isEqualByComparingTo("1000");
    }

    @Test
    void singleUseCardIsReservedThenPermanentlyConsumedOnCapture() {
        UUID account = fundedCard(new BigDecimal("800"), true, null, NOW.plusSeconds(60));
        var first = authorize("virtual-single", PaymentChannel.TERMINAL);
        assertThat(first.status()).isEqualTo(PaymentStatus.AUTORISEE);
        assertThat(cardStatus(account)).isEqualTo("ACTIVE");
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE cards SET status='USED', version=version+1 WHERE account_id=?", account))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> authorize("second-single", PaymentChannel.TERMINAL, 100, "second-single-key"))
                .isInstanceOf(PaymentAuthorizationService.SingleUseConflict.class);
        assertThat(available(account)).isEqualByComparingTo("400");
        assertThat(authorize("virtual-single", PaymentChannel.TERMINAL, 60000, "single-replay-key"))
                .isEqualTo(first);
        capture("virtual-single");
        assertThat(cardStatus(account)).isEqualTo("USED");
        assertThat(available(account)).isEqualByComparingTo("400");
        assertThat(authorize("virtual-single", PaymentChannel.TERMINAL)).isEqualTo(first);
        assertThat(authorize("after-capture", PaymentChannel.TERMINAL, 100, "after-capture-key").reason())
                .isEqualTo(PaymentDecisionReason.CARD_ALREADY_USED);
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE cards SET status='ACTIVE', version=version+1 WHERE account_id=?", account))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private String cardStatus(UUID account) {
        return jdbc.queryForObject("SELECT status FROM cards WHERE account_id=?", String.class, account);
    }

    private DecisionResponse capture(String id) {
        return captures.capture(id, new CaptureRequest("capture-" + id, 60000, "MAD"), "test-switch",
                "capture-key-" + id, new PaymentBusinessCalendar("UTC", "00:00"));
    }

    private void cancel(String id) {
        holds.releaseForCancellation(id, PaymentDecisionReason.MERCHANT_CANCELLATION,
                new PaymentBusinessCalendar("UTC", "00:00"));
    }

    @Test
    void httpCaptureChecksTransactionAndReplaysDecision() throws Exception {
        var account = fundedCard();
        authorize("http-capture", PaymentChannel.TERMINAL);
        var controller = new ma.cartati.issuer.payment.controller.PaymentCaptureController(captures,
                Optional.of(new PaymentBusinessCalendar("UTC", "00:00")));
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new ma.cartati.issuer.exception.IssuerExceptionHandler()).build();
        var principal = org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(
                new PaymentAuthorizationController.SwitchPrincipal("test-switch"), null, java.util.List.of());
        java.util.function.BiFunction<String, Integer, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder>
                request = (id, amount) -> org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/transactions/{id}/capture", id).principal(principal).contentType("application/json")
                .header("Idempotency-Key", "http-capture-key-1").header("X-Correlation-ID", "capture-test")
                .content("""
                        {"operationId":"op-http-capture","amount":%d,"currency":"MAD"}
                        """.formatted(amount));
        assertThat(mvc.perform(request.apply("missing", 60000)).andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(mvc.perform(request.apply("http-capture", 59999)).andReturn().getResponse().getStatus()).isEqualTo(409);
        var response = mvc.perform(request.apply("http-capture", 60000)).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsString()).contains("CAPTUREE", "http-capture");
        assertThat(mvc.perform(request.apply("http-capture", 60000)).andReturn().getResponse().getContentAsString())
                .isEqualTo(response.getContentAsString());
        assertThat(mvc.perform(request.apply("http-capture", 59999)).andReturn().getResponse().getStatus()).isEqualTo(409);
        assertThat(available(account)).isEqualByComparingTo("400");
    }

    @Test
    void concurrentCaptureReplaysOneDebitAndConsumesBothLimits() throws Exception {
        var account = fundedCard();
        String id = "parallel-capture";
        authorize(id, PaymentChannel.TERMINAL);
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<DecisionResponse> task = () -> {
                barrier.await(10, TimeUnit.SECONDS);
                return capture(id);
            };
            var left = pool.submit(task);
            var right = pool.submit(task);
            var decision = left.get(30, TimeUnit.SECONDS);
            assertThat(decision.status()).isEqualTo(PaymentStatus.CAPTUREE);
            assertThat(right.get(30, TimeUnit.SECONDS)).isEqualTo(decision);
        }
        var source = sources.findById(account).orElseThrow();
        assertThat(source.getBookedBalance()).isEqualByComparingTo("400");
        assertThat(source.getReservedAmount()).isZero();
        assertThat(source.getAvailableBalance()).isEqualByComparingTo("400");
        var payment = payments.findByTransactionId(id).orElseThrow();
        assertThat(reservations.findByPaymentTransactionId(payment.getId()).orElseThrow().getStatus().name())
                .isEqualTo("CAPTURED");
        assertThat(jdbc.queryForList("SELECT id FROM ledger_entries WHERE transaction_id=? AND entry_type='CAPTURE'",
                UUID.class, id)).containsExactly(payment.getCaptureLedgerEntryId());
        for (var period : LimitPeriod.values()) {
            var start = new PaymentBusinessCalendar("UTC", "00:00").window(period, NOW).start();
            var usage = usages.findByCardIdAndPeriodTypeAndPeriodStart(payment.getCardId(), period, start).orElseThrow();
            assertThat(usage.getReservedAmount()).isZero();
            assertThat(usage.getCapturedAmount()).isEqualByComparingTo("600");
        }
        assertThatThrownBy(() -> captures.capture(id, new CaptureRequest("changed", 60000, "MAD"),
                "test-switch", "capture-key-" + id, new PaymentBusinessCalendar("UTC", "00:00")))
                .isInstanceOf(IdempotencyService.IdempotencyConflictException.class);
    }

    @Test
    void captureRollbackRestoresHoldLedgerAndReplayKey() {
        var account = fundedCard();
        String id = "rollback-capture";
        authorize(id, PaymentChannel.TERMINAL);
        var calendar = new PaymentBusinessCalendar("UTC", "00:00");
        assertThatThrownBy(() -> captures.capture(id, new CaptureRequest("capture-" + id, 60000, "MAD"),
                "test-switch", "capture-key-" + id, (period, time) -> calendar.window(period, time.minusSeconds(86400))))
                .isInstanceOf(IllegalStateException.class).hasMessage("Missing reserved limit usage");
        assertThat(sources.findById(account).orElseThrow().getBookedBalance()).isEqualByComparingTo("1000");
        assertThat(payments.findByTransactionId(id).orElseThrow().isAuthorized()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE transaction_id=?", Long.class, id))
                .isZero();
        assertThat(capture(id).status()).isEqualTo(PaymentStatus.CAPTUREE);
    }

    @Test
    void rejectsPartialWrongCurrencyPendingAndCancelledCapture() {
        var account = fundedCard();
        String id = "reject-capture";
        authorize(id, PaymentChannel.TERMINAL);
        for (var input : java.util.List.of(new CaptureRequest("partial", 59999, "MAD"),
                new CaptureRequest("currency", 60000, "EUR"))) {
            assertThatThrownBy(() -> captures.capture(id, input, "test-switch", "capture-key-" + id,
                    new PaymentBusinessCalendar("UTC", "00:00"))).isInstanceOf(PaymentCaptureService.Conflict.class);
        }
        assertThat(available(account)).isEqualByComparingTo("400");
        cancel(id);
        assertThatThrownBy(() -> capture(id)).isInstanceOf(PaymentCaptureService.Conflict.class);
        authorize("pending-capture", PaymentChannel.ONLINE);
        assertThatThrownBy(() -> capture("pending-capture")).isInstanceOf(PaymentCaptureService.Conflict.class);
        assertThat(available(account)).isEqualByComparingTo("1000");
    }

    @Test
    void cancellationReleasesOnlyOnceAndRollsBackOnMissingUsage() {
        UUID account = fundedCard();
        String id = "release-once";
        authorize(id, PaymentChannel.TERMINAL);
        var reason = PaymentDecisionReason.MERCHANT_CANCELLATION;
        var calendar = new PaymentBusinessCalendar("UTC", "00:00");
        assertThatThrownBy(() -> holds.releaseForCancellation(id, reason,
                (period, time) -> calendar.window(period, time.minusSeconds(86400))))
                .isInstanceOf(IllegalStateException.class);
        assertThat(available(account)).isEqualByComparingTo("400");
        assertThat(payments.findByTransactionId(id).orElseThrow().isAuthorized()).isTrue();
        holds.releaseForCancellation(id, reason, calendar);
        holds.releaseForCancellation(id, reason, calendar);
        var payment = payments.findByTransactionId(id).orElseThrow();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.ANNULEE);
        assertThat(reservations.findByPaymentTransactionId(payment.getId()).orElseThrow().getStatus().name())
                .isEqualTo("RELEASED");
        assertThat(available(account)).isEqualByComparingTo("1000");
        for (var period : LimitPeriod.values()) {
            var start = calendar.window(period, NOW).start();
            assertThat(usages.findByCardIdAndPeriodTypeAndPeriodStart(payment.getCardId(), period, start)
                    .orElseThrow().getReservedAmount()).isZero();
        }
    }

    @Test
    void concurrentCancellationsPreserveOtherReservationAndBookedBalance() throws Exception {
        UUID account = fundedCard();
        var calendar = new PaymentBusinessCalendar("UTC", "00:00");
        String id = "release-parallel";
        assertThat(authorize(id, PaymentChannel.TERMINAL, 20000, "release-parallel-key").status())
                .isEqualTo(PaymentStatus.AUTORISEE);
        assertThat(authorize("keep-reserved", PaymentChannel.TERMINAL, 30000, "keep-reserved-key").status())
                .isEqualTo(PaymentStatus.AUTORISEE);
        assertThat(available(account)).isEqualByComparingTo("500");

        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Void> cancel = () -> {
                barrier.await(10, TimeUnit.SECONDS);
                holds.releaseForCancellation(id, PaymentDecisionReason.MERCHANT_CANCELLATION, calendar);
                return null;
            };
            var first = pool.submit(cancel);
            var second = pool.submit(cancel);
            first.get(30, TimeUnit.SECONDS);
            second.get(30, TimeUnit.SECONDS);
        }

        var source = sources.findById(account).orElseThrow();
        assertThat(source.getBookedBalance()).isEqualByComparingTo("1000");
        assertThat(source.getReservedAmount()).isEqualByComparingTo("300");
        assertThat(source.getAvailableBalance()).isEqualByComparingTo("700");
        assertThat(payments.findByTransactionId(id).orElseThrow().getStatus()).isEqualTo(PaymentStatus.ANNULEE);
        var other = payments.findByTransactionId("keep-reserved").orElseThrow();
        assertThat(other.isAuthorized()).isTrue();
        assertThat(reservations.findByPaymentTransactionId(other.getId()).orElseThrow().getStatus().name())
                .isEqualTo("ACTIVE");
        for (var period : LimitPeriod.values()) {
            var start = calendar.window(period, NOW).start();
            assertThat(usages.findByCardIdAndPeriodTypeAndPeriodStart(other.getCardId(), period, start)
                    .orElseThrow().getReservedAmount()).isEqualByComparingTo("300");
        }
    }

    @Test
    void releasedReservationDoesNotConsumeSingleUseCard() {
        UUID account = fundedCard(new BigDecimal("800"), true, null, NOW.plusSeconds(60));
        authorize("single-cancel", PaymentChannel.TERMINAL);
        cancel("single-cancel");
        assertThat(cardStatus(account)).isEqualTo("ACTIVE");
        assertThat(available(account)).isEqualByComparingTo("1000");
        assertThat(authorize("single-new", PaymentChannel.TERMINAL).status()).isEqualTo(PaymentStatus.AUTORISEE);
    }

    @Test
    void competingPurchasesOnSingleUseCardCannotBothReserveEvenWithEnoughMoney() throws Exception {
        UUID account = fundedCard(new BigDecimal("800"), true, null, NOW.plusSeconds(60));
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var attempts = java.util.List.of("single-left", "single-right").stream().map(id -> pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                try {
                    return authorize(id, PaymentChannel.TERMINAL, 10000, "concurrent-key-" + id).status().name();
                } catch (PaymentAuthorizationService.SingleUseConflict conflict) {
                    return "CONFLICT";
                }
            })).toList();
            assertThat(java.util.List.of(attempts.getFirst().get(30, TimeUnit.SECONDS),
                    attempts.getLast().get(30, TimeUnit.SECONDS))).containsExactlyInAnyOrder("AUTORISEE", "CONFLICT");
        }
        assertThat(available(account)).isEqualByComparingTo("900");
        assertThat(cardStatus(account)).isEqualTo("ACTIVE");
    }

    @Test
    void virtualExpiryDuringOtpRefusesWithoutReserving() {
        var expiry = NOW.plusSeconds(30);
        var account = fundedCard(new BigDecimal("800"), false, "shop", expiry);
        String id = "cfl83-otp-expiry";
        assertThat(authorize(id, PaymentChannel.ONLINE).status()).isEqualTo(PaymentStatus.EN_ATTENTE);
        when(bankAccountClock.instant()).thenReturn(expiry);
        try {
            var decision = confirm(id, "expiry", false);
            assertThat(decision.status()).isEqualTo(PaymentStatus.REFUSEE);
            assertThat(decision.reason()).isEqualTo(PaymentDecisionReason.CARD_EXPIRED);
            assertThat(confirm(id, "expiry", false)).isEqualTo(decision);
            var payment = payments.findByTransactionId(id).orElseThrow();
            assertThat(reservations.findByPaymentTransactionId(payment.getId())).isEmpty();
            assertSourceBalances(account, "1000", "0", "1000");
        } finally {
            when(bankAccountClock.instant()).thenReturn(NOW);
        }
    }

    @Test
    void expiredVirtualCardCanRefundOriginalCaptureWithoutAllowingAnotherPurchase() {
        var expiry = NOW.plusSeconds(30);
        var account = fundedCard(new BigDecimal("800"), false, "shop", expiry);
        String id = "cfl83-expired-refund";
        authorize(id, PaymentChannel.TERMINAL);
        capture(id);
        when(bankAccountClock.instant()).thenReturn(expiry.plusSeconds(1));
        try {
            assertThat(refund(id, "cfl83-partial", 10000).status()).isEqualTo(PaymentStatus.CAPTUREE);
            assertSourceBalances(account, "500", "0", "500");
            assertThat(refund(id, "cfl83-final", 50000).status()).isEqualTo(PaymentStatus.REMBOURSEE);
            assertThat(authorize("cfl83-expired-new", PaymentChannel.TERMINAL).reason())
                    .isEqualTo(PaymentDecisionReason.CARD_EXPIRED);
            assertSourceBalances(account, "1000", "0", "1000");
        } finally {
            when(bankAccountClock.instant()).thenReturn(NOW);
        }
    }

    @Test
    void virtualExpiryAtCurrentInstantIsFinalAndHasNoAuthorizationCode() {
        UUID account = fundedCard(new BigDecimal("800"), false, null, NOW);
        var result = authorize("virtual-expired", PaymentChannel.TERMINAL);
        assertThat(result.reason()).isEqualTo(PaymentDecisionReason.CARD_EXPIRED);
        assertThat(result.authorizationCode()).isNull();
        assertThat(available(account)).isEqualByComparingTo("1000");
    }

    @Test
    void reusableBudgetReturnsAfterReleaseAndCannotExceedOriginalMaximum() {
        UUID account = fundedCard(new BigDecimal("800"), false, null, NOW.plusSeconds(60));
        authorize("multi-cancel", PaymentChannel.TERMINAL);
        var cardId = payments.findByTransactionId("multi-cancel").orElseThrow().getCardId();
        assertThat(payments.committedVirtualBudget(cardId)).isEqualByComparingTo("600");
        cancel("multi-cancel");
        assertThat(payments.committedVirtualBudget(cardId)).isZero();
        assertThat(authorize("over-restored", PaymentChannel.TERMINAL, 80001, "over-restored-key").reason())
                .isEqualTo(PaymentDecisionReason.VIRTUAL_BUDGET_EXCEEDED);
        assertThat(authorize("multi-retry", PaymentChannel.TERMINAL, 80000, "multi-retry-key-1").status())
                .isEqualTo(PaymentStatus.AUTORISEE);
    }

    private DecisionResponse refund(String id, String refundId, long cents) {
        return refundService.refund(id, new RefundRequest(refundId, cents, "MAD"), "test-switch",
                "refund-request-" + refundId);
    }

    @Test
    void refundRejectsMissingPendingRefusedAuthorizedAndCancelledPayments() {
        var account = fundedCard();
        assertThatThrownBy(() -> refund("cfl84-missing", "missing-credit", 1))
                .isInstanceOf(PaymentAuthorizationService.PaymentNotFound.class);
        assertThat(authorize("cfl84-pending", PaymentChannel.ONLINE).status()).isEqualTo(PaymentStatus.EN_ATTENTE);
        assertThat(authorize("cfl84-refused", PaymentChannel.TERMINAL, 100001, "cfl84-refused-key").status())
                .isEqualTo(PaymentStatus.REFUSEE);
        assertThat(authorize("cfl84-cancel", PaymentChannel.TERMINAL).status()).isEqualTo(PaymentStatus.AUTORISEE);
        for (String id : java.util.List.of("cfl84-pending", "cfl84-refused", "cfl84-cancel")) {
            assertThatThrownBy(() -> refund(id, "credit-" + id, 1)).isInstanceOf(PaymentRefundService.Conflict.class);
        }
        assertSourceBalances(account, "1000", "600", "400");
        assertThat(reverse("cfl84-cancel", "cfl84-reversal-key").status()).isEqualTo(PaymentStatus.ANNULEE);
        assertThatThrownBy(() -> refund("cfl84-cancel", "credit-after-cancel", 1))
                .isInstanceOf(PaymentRefundService.Conflict.class);
        assertSourceBalances(account, "1000", "0", "1000");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE funding_source_id=?",
                Long.class, account)).isZero();
    }

    @Test
    void complementaryConcurrentRefundsCloseTheCaptureAndLinkBothCredits() throws Exception {
        var account = fundedCard();
        String id = "cfl84-split";
        authorize(id, PaymentChannel.TERMINAL);
        capture(id);
        var captureId = payments.findByTransactionId(id).orElseThrow().getCaptureLedgerEntryId();
        var results = compete(() -> refund(id, "cfl84-left", 12345), () -> refund(id, "cfl84-right", 47655));
        assertThat(results).extracting(DecisionResponse::status)
                .containsExactlyInAnyOrder(PaymentStatus.CAPTUREE, PaymentStatus.REMBOURSEE);
        assertThat(refund(id, "cfl84-left", 12345)).isEqualTo(results.getFirst());
        assertThat(refund(id, "cfl84-right", 47655)).isEqualTo(results.getLast());
        assertThatThrownBy(() -> refund(id, "cfl84-extra", 1)).isInstanceOf(PaymentRefundService.Conflict.class);
        var payment = payments.findByTransactionId(id).orElseThrow();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REMBOURSEE);
        assertThat(jdbc.queryForList("""
                SELECT r.refund_id FROM refunds r JOIN ledger_entries e ON e.id = r.ledger_entry_id
                WHERE r.payment_transaction_id = ? AND e.original_entry_id = ? AND e.funding_source_id = ?
                  AND e.transaction_id = ? AND e.operation_id = r.refund_id AND e.amount = r.amount
                  AND e.currency = r.currency AND e.direction = 'CREDIT' AND e.entry_type = 'REFUND'
                """, String.class, payment.getId(), captureId, account, id))
                .containsExactlyInAnyOrder("cfl84-left", "cfl84-right");
        assertSourceBalances(account, "1000", "0", "1000");
    }

    @Test
    void failureAfterRefundFlushRollsBackCreditStatusAndReplayBeforeRetry() {
        var account = fundedCard();
        String id = "cfl84-rollback";
        authorize(id, PaymentChannel.TERMINAL);
        capture(id);
        var paymentId = payments.findByTransactionId(id).orElseThrow().getId();
        assertThatThrownBy(() -> refundService.refund(id, new RefundRequest("cfl84-final", 60000, "EUR"),
                "test-switch", "refund-request-cfl84-final")).isInstanceOf(PaymentRefundService.Conflict.class);
        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
            assertThat(refund(id, "cfl84-final", 60000).status()).isEqualTo(PaymentStatus.REMBOURSEE);
            entities.flush();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM refunds WHERE payment_transaction_id=?",
                    Long.class, paymentId)).isEqualTo(1L);
            throw new IllegalStateException("Simulated failure before commit");
        })).isInstanceOf(IllegalStateException.class).hasMessage("Simulated failure before commit");
        assertSourceBalances(account, "400", "0", "400");
        assertThat(payments.findByTransactionId(id).orElseThrow().getStatus()).isEqualTo(PaymentStatus.CAPTUREE);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refunds WHERE payment_transaction_id=?",
                Long.class, paymentId)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE transaction_id=? AND entry_type='REFUND'",
                Long.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_records WHERE operation_type='PAYMENT_REFUND' AND idempotency_key=?",
                Long.class, "refund-request-cfl84-final")).isZero();
        assertThat(refund(id, "cfl84-final", 60000).status()).isEqualTo(PaymentStatus.REMBOURSEE);
        assertSourceBalances(account, "1000", "0", "1000");
    }

    @Test
    void refundHttpReplaysTheOriginalResponseAndRejectsReusedIdentifiers() throws Exception {
        var account = fundedCard();
        String id = "refund-http";
        authorize(id, PaymentChannel.TERMINAL);
        capture(id);
        var controller = new ma.cartati.issuer.payment.controller.PaymentRefundController(refundService);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new ma.cartati.issuer.exception.IssuerExceptionHandler()).build();
        var principal = org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(
                new PaymentAuthorizationController.SwitchPrincipal("test-switch"), null, java.util.List.of());
        java.util.function.BiFunction<String, Integer, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder>
                request = (key, cents) -> org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/transactions/{id}/refunds", id).principal(principal).contentType("application/json")
                .header("Idempotency-Key", key).header("X-Correlation-ID", "refund-test")
                .content("""
                        {"refundId":"refund-http-full","amount":%d,"currency":"MAD"}
                        """.formatted(cents));
        // Reusing a key for a different operation type must not replay the capture.
        String key = "capture-key-" + id;
        assertThat(mvc.perform(request.apply(key, 0)).andReturn().getResponse().getStatus()).isEqualTo(400);
        var result = mvc.perform(request.apply(key, 60000)).andReturn().getResponse();
        assertThat(result.getStatus()).isEqualTo(200);
        assertThat(result.getContentAsString()).contains("REMBOURSEE", id);
        assertThat(mvc.perform(request.apply(key, 60000)).andReturn().getResponse().getContentAsString())
                .isEqualTo(result.getContentAsString());
        assertThat(mvc.perform(request.apply(key, 59999)).andReturn().getResponse().getStatus()).isEqualTo(409);
        assertThat(mvc.perform(request.apply("refund-alternate-key", 60000)).andReturn()
                .getResponse().getStatus()).isEqualTo(409);
        assertThat(available(account)).isEqualByComparingTo("1000");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE transaction_id=? AND entry_type='REFUND'",
                Long.class, id)).isEqualTo(1L);
    }

    @Test
    void parallelRefundRetriesCreditOnceAndPreserveInitialDecision() throws Exception {
        UUID account = fundedCard();
        String id = "refund-retry";
        authorize(id, PaymentChannel.TERMINAL);
        capture(id);
        var barrier = new CyclicBarrier(2);
        DecisionResponse partial;
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<DecisionResponse> task = () -> {
                barrier.await(10, TimeUnit.SECONDS);
                return refund(id, "refund-partial", 15001);
            };
            var first = pool.submit(task);
            var second = pool.submit(task);
            partial = first.get(30, TimeUnit.SECONDS);
            assertThat(second.get(30, TimeUnit.SECONDS)).isEqualTo(partial);
        }
        assertThat(partial.status()).isEqualTo(PaymentStatus.CAPTUREE);
        assertThat(available(account)).isEqualByComparingTo("550.01");
        assertThatThrownBy(() -> refund(id, "refund-partial", 15002))
                .isInstanceOf(IdempotencyService.IdempotencyConflictException.class);
        assertThatThrownBy(() -> refund(id, "refund-over", 45000)).isInstanceOf(PaymentRefundService.Conflict.class);
        var full = refund(id, "refund-rest", 44999);
        assertThat(full.status()).isEqualTo(PaymentStatus.REMBOURSEE);
        assertThat(refund(id, "refund-rest", 44999)).isEqualTo(full);
        assertThat(refund(id, "refund-partial", 15001)).isEqualTo(partial);
        assertThat(available(account)).isEqualByComparingTo("1000");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE transaction_id=? AND entry_type='REFUND'",
                Long.class, id)).isEqualTo(2L);
    }

    @Test
    void simultaneousDistinctRefundsCannotExceedCapture() throws Exception {
        var account = fundedCard();
        String id = "refund-competing";
        authorize(id, PaymentChannel.TERMINAL);
        capture(id);
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = java.util.List.of("refund-left", "refund-right").stream().map(refundId -> pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                try {
                    return refund(id, refundId, 40000).status().name();
                } catch (PaymentRefundService.Conflict conflict) {
                    return "CONFLICT";
                }
            })).toList();
            assertThat(java.util.List.of(results.getFirst().get(30, TimeUnit.SECONDS),
                    results.getLast().get(30, TimeUnit.SECONDS))).containsExactlyInAnyOrder("CAPTUREE", "CONFLICT");
        }
        assertThat(available(account)).isEqualByComparingTo("800");
    }

    @Test
    void partialAndFullRefundsRestoreOnlyTheCreditedAmountsAcrossPurchases() {
        UUID account = fundedCard(new BigDecimal("800"), false, null, NOW.plusSeconds(60));
        String id = "multi-capture";
        authorize(id, PaymentChannel.TERMINAL);
        capture(id);
        var cardId = payments.findByTransactionId(id).orElseThrow().getCardId();
        assertThat(payments.committedVirtualBudget(cardId)).isEqualByComparingTo("600");
        assertThat(refund(id, "credit-first", 15000).status()).isEqualTo(PaymentStatus.CAPTUREE);
        assertThat(payments.committedVirtualBudget(cardId)).isEqualByComparingTo("450");
        assertThat(authorize("over-partial", PaymentChannel.TERMINAL, 35001, "over-partial-key").reason())
                .isEqualTo(PaymentDecisionReason.VIRTUAL_BUDGET_EXCEEDED);
        assertThat(authorize("after-partial", PaymentChannel.TERMINAL, 35000, "after-partial-key").status())
                .isEqualTo(PaymentStatus.AUTORISEE);
        assertThat(refund(id, "credit-second", 45000).status()).isEqualTo(PaymentStatus.REMBOURSEE);
        assertThat(payments.committedVirtualBudget(cardId)).isEqualByComparingTo("350");
        assertThat(authorize("after-complete", PaymentChannel.TERMINAL, 45000, "after-complete-key").status())
                .isEqualTo(PaymentStatus.AUTORISEE);
        assertThat(payments.committedVirtualBudget(cardId)).isEqualByComparingTo("800");
    }

    @Test
    void refundDoesNotReactivateUsedCard() {
        UUID account = fundedCard(new BigDecimal("800"), true, null, NOW.plusSeconds(60));
        authorize("used-refund", PaymentChannel.TERMINAL);
        capture("used-refund");
        assertThat(refund("used-refund", "credit-used", 60000).status()).isEqualTo(PaymentStatus.REMBOURSEE);
        assertThat(cardStatus(account)).isEqualTo("USED");
        assertThat(authorize("reuse-after-refund", PaymentChannel.TERMINAL).reason())
                .isEqualTo(PaymentDecisionReason.CARD_ALREADY_USED);
        assertThat(available(account)).isEqualByComparingTo("1000");
    }

    @Test
    void closedCardDoesNotCreateAPaymentOrHold() {
        UUID account = fundedCard();
        jdbc.update("UPDATE cards SET status='CLOSED', version=version+1 WHERE account_id=?", account);
        assertThatThrownBy(() -> authorize("closed-card", PaymentChannel.TERMINAL))
                .isInstanceOf(PaymentAuthorizationService.InstrumentUnavailable.class);
        assertThat(payments.findByTransactionId("closed-card")).isEmpty();
        assertThat(available(account)).isEqualByComparingTo("1000");
    }

    private DecisionResponse reverse(String id, String key) {
        return reversalService.reverse(id, new ReversalRequest("reverse-" + id, PaymentDecisionReason.ISSUER_TIMEOUT),
                "test-switch", key, new PaymentBusinessCalendar("UTC", "00:00"));
    }

    @Test
    void earlyReversalCannotBeReactivatedByLateRequest() {
        UUID account = fundedCard();
        var initial = reverse("late-auth", "early-reversal-key");
        assertThat(initial.status()).isEqualTo(PaymentStatus.ANNULEE);
        assertThat(reverse("late-auth", "early-reversal-key")).isEqualTo(initial);
        var cancelled = authorize("late-auth", PaymentChannel.TERMINAL);
        assertThat(cancelled).isEqualTo(new DecisionResponse("late-auth", PaymentStatus.ANNULEE,
                PaymentDecisionReason.ISSUER_TIMEOUT, null));
        assertThat(authorize("late-auth", PaymentChannel.TERMINAL, 60000, "late-auth-second-key"))
                .isEqualTo(cancelled);
        assertThat(payments.findByTransactionId("late-auth")).isEmpty();
        assertThat(available(account)).isEqualByComparingTo("1000");
    }

    @Test
    void timeoutAfterAuthorizationReleasesOnceEvenWithConcurrentRetries() throws Exception {
        var account = fundedCard();
        String id = "timeout-authorized";
        authorize(id, PaymentChannel.TERMINAL);
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return reverse(id, "reversal-retry-key-1");
            });
            var second = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return reverse(id, "reversal-retry-key-2");
            });
            var decision = first.get(30, TimeUnit.SECONDS);
            assertThat(decision.status()).isEqualTo(PaymentStatus.ANNULEE);
            assertThat(second.get(30, TimeUnit.SECONDS)).isEqualTo(decision);
            assertThat(reverse(id, "reversal-retry-key-1")).isEqualTo(decision);
        }
        var payment = payments.findByTransactionId(id).orElseThrow();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.ANNULEE);
        var hold = reservations.findByPaymentTransactionId(payment.getId()).orElseThrow();
        assertThat(hold.getStatus().name()).isEqualTo("RELEASED");
        assertThat(reversals.findByTransactionId(id).orElseThrow().getFundReservationId()).isEqualTo(hold.getId());
        assertThatThrownBy(() -> capture(id)).isInstanceOf(PaymentCaptureService.Conflict.class);
        assertThat(available(account)).isEqualByComparingTo("1000");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE transaction_id=?", Long.class, id))
                .isZero();
    }

    @Test
    void reversalInvalidatesPendingOtpWithoutCreatingReservation() {
        var account = fundedCard();
        String id = "reversal-otp";
        authorize(id, PaymentChannel.ONLINE);
        assertThat(reverse(id, "reversal-pending-key").status()).isEqualTo(PaymentStatus.ANNULEE);
        var payment = payments.findByTransactionId(id).orElseThrow();
        assertThat(challenges.findByPaymentTransactionId(payment.getId()).orElseThrow().getStatus().name())
                .isEqualTo("INVALIDATED");
        assertThatThrownBy(() -> confirm(id, "late", false)).isInstanceOf(PaymentOtpService.Conflict.class);
        assertThat(reservations.findByPaymentTransactionId(payment.getId())).isEmpty();
        assertThat(available(account)).isEqualByComparingTo("1000");
    }

    @Test
    void reversalAndCaptureCannotBothCommit() throws Exception {
        var account = fundedCard();
        String id = "capture-reversal-race";
        authorize(id, PaymentChannel.TERMINAL);
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var debit = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                try { return capture(id).status(); }
                catch (PaymentCaptureService.Conflict conflict) { return null; }
            });
            var cancellation = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                try { return reverse(id, "race-reversal-key").status(); }
                catch (PaymentReversalService.Conflict conflict) { return null; }
            });
            var captured = debit.get(30, TimeUnit.SECONDS);
            var cancelled = cancellation.get(30, TimeUnit.SECONDS);
            var payment = payments.findByTransactionId(id).orElseThrow();
            assertThat(java.util.Arrays.asList(captured, cancelled)).containsExactlyInAnyOrder(payment.getStatus(), null);
            boolean won = payment.getStatus() == PaymentStatus.CAPTUREE;
            assertThat(reversals.findByTransactionId(id).isPresent()).isEqualTo(!won);
            assertThat(available(account)).isEqualByComparingTo(won ? "400" : "1000");
            assertThat(sources.findById(account).orElseThrow().getReservedAmount()).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE transaction_id=?", Long.class, id))
                    .isEqualTo(won ? 1L : 0L);
        }
    }

    @Test
    void httpReversalChecksReasonReplayAndCapturedState() throws Exception {
        var account = fundedCard();
        authorize("already-captured", PaymentChannel.TERMINAL);
        capture("already-captured");
        authorize("merchant-cancel", PaymentChannel.TERMINAL, 10000, "auth-merchant-cancel");
        var controller = new PaymentReversalController(reversalService, Optional.of(new PaymentBusinessCalendar("UTC", "00:00")));
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new ma.cartati.issuer.exception.IssuerExceptionHandler()).build();
        var principal = org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(
                new PaymentAuthorizationController.SwitchPrincipal("test-switch"), null, java.util.List.of());
        java.util.function.BiFunction<String, String, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder>
                request = (id, reason) -> org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/transactions/{id}/reversal", id).principal(principal).contentType("application/json")
                .header("Idempotency-Key", "reversal-http-key-1").header("X-Correlation-ID", "reversal-http")
                .content("""
                        {"operationId":"op-http-reversal","reason":"%s"}
                        """.formatted(reason));
        assertThat(mvc.perform(request.apply("merchant-cancel", "BAD")).andReturn().getResponse().getStatus()).isEqualTo(400);
        assertThat(mvc.perform(request.apply("already-captured", "ISSUER_TIMEOUT")).andReturn()
                .getResponse().getStatus()).isEqualTo(409);
        assertThat(reversals.findByTransactionId("already-captured")).isEmpty();
        var response = mvc.perform(request.apply("merchant-cancel", "MERCHANT_CANCELLATION")).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsString()).contains("ANNULEE", "MERCHANT_CANCELLATION", "merchant-cancel");
        assertThat(mvc.perform(request.apply("merchant-cancel", "MERCHANT_CANCELLATION")).andReturn()
                .getResponse().getContentAsString()).isEqualTo(response.getContentAsString());
        assertThat(mvc.perform(request.apply("merchant-cancel", "ISSUER_TIMEOUT")).andReturn()
                .getResponse().getStatus()).isEqualTo(409);
        assertThat(available(account)).isEqualByComparingTo("400");
    }

    @Test
    void changedAmountWithAnotherKeyCannotReserveTwiceForSameTransaction() {
        UUID account = fundedCard();
        var original = authorize("changed-input", PaymentChannel.TERMINAL);
        assertThatThrownBy(() -> authorize("changed-input", PaymentChannel.TERMINAL, 100, "changed-input-key-2"))
                .isInstanceOf(IdempotencyService.IdempotencyConflictException.class);
        assertThat(authorize("changed-input", PaymentChannel.TERMINAL)).isEqualTo(original);
        assertThat(available(account)).isEqualByComparingTo("400");
    }

    @Test
    void walletUsesIssuerReferenceAndReplaysAcrossKeysWithoutJwe() {
        UUID account = fundedCard();
        var reference = walletReference(account);
        clearInvocations(verification);
        var input = wallet("wallet-buy", reference, "shop", "MAD", 12345);
        var calendar = new PaymentBusinessCalendar("UTC", "00:00");
        var first = authorizations.authorize(input, "test-switch", "wallet-first-key-1", calendar);
        assertThat(first.status()).isEqualTo(PaymentStatus.AUTORISEE);
        assertThat(authorizations.authorize(input, "test-switch", "wallet-other-key-2", calendar)).isEqualTo(first);
        assertThat(authorizations.authorize(input, "test-switch", "wallet-other-key-2", calendar)).isEqualTo(first);
        var stored = payments.findByTransactionId("wallet-buy").orElseThrow();
        assertThat(stored.getChannel()).isEqualTo(PaymentChannel.MOBILE_WALLET);
        assertThat(stored.getFundingSourceId()).isEqualTo(account);
        assertThat(available(account)).isEqualByComparingTo("876.55");
        assertThat(jdbc.queryForList("SELECT reserved_amount FROM limit_usages WHERE card_id=?",
                BigDecimal.class, stored.getCardId())).hasSize(2)
                .allSatisfy(amount -> assertThat(amount).isEqualByComparingTo("123.45"));
        verifyNoInteractions(verification);
    }

    private String walletReference(UUID account) {
        return jdbc.queryForObject("SELECT card_reference FROM cards WHERE account_id=?", UUID.class, account).toString();
    }

    private AuthorizationRequest wallet(String id, String reference, String merchant, String currency, long cents) {
        return new AuthorizationRequest(id, cents, currency, merchant, PaymentChannel.MOBILE_WALLET,
                null, null, null, null, reference);
    }

    @Test
    void walletRejectsChangedBusinessFieldsAndAnotherCaller() {
        UUID account = fundedCard();
        UUID other = fundedCard();
        String ref = walletReference(account);
        String id = "wallet-conflict";
        var calendar = new PaymentBusinessCalendar("UTC", "00:00");
        var input = wallet(id, ref, "shop", "MAD", 100);
        var decision = authorizations.authorize(input, "test-switch", "wallet-conflict-1", calendar);
        for (var changed : java.util.List.of(wallet(id, ref, "shop", "MAD", 101),
                wallet(id, ref, "other", "MAD", 100), wallet(id, ref, "shop", "EUR", 100),
                wallet(id, walletReference(other), "shop", "MAD", 100))) {
            assertThatThrownBy(() -> authorizations.authorize(changed, "test-switch", "wallet-conflict-2", calendar))
                    .isInstanceOf(IdempotencyService.IdempotencyConflictException.class);
        }
        assertThatThrownBy(() -> authorizations.authorize(input, "another-switch", "wallet-conflict-3", calendar))
                .isInstanceOf(IdempotencyService.IdempotencyConflictException.class);
        assertThat(authorizations.authorize(input, "test-switch", "wallet-conflict-2", calendar)).isEqualTo(decision);
        assertThat(available(account)).isEqualByComparingTo("999");
        assertThat(available(other)).isEqualByComparingTo("1000");
    }

    @Test
    void walletRefusesInsufficientBalanceAndReplaysWithoutReservation() {
        UUID account = fundedCard();
        var input = wallet("wallet-refusal", walletReference(account), "shop", "MAD", 100001);
        var calendar = new PaymentBusinessCalendar("UTC", "00:00");
        var decision = authorizations.authorize(input, "test-switch", "wallet-refusal-01", calendar);
        assertThat(decision.reason()).isEqualTo(PaymentDecisionReason.INSUFFICIENT_FUNDS);
        assertThat(authorizations.authorize(input, "test-switch", "wallet-refusal-02", calendar)).isEqualTo(decision);
        assertThat(available(account)).isEqualByComparingTo("1000");
    }

    @Test
    void invalidWalletReferenceCannotReachFinancialProcessing() {
        var calendar = new PaymentBusinessCalendar("UTC", "00:00");
        var malformed = wallet("wallet-invalid", "not-a-reference", "shop", "MAD", 100);
        var absent = wallet("wallet-invalid", UUID.randomUUID().toString(), "shop", "MAD", 100);
        assertThatThrownBy(() -> authorizations.authorize(malformed, "test-switch", "wallet-invalid-01", calendar))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> authorizations.authorize(absent, "test-switch", "wallet-invalid-01", calendar))
                .isInstanceOf(PaymentAuthorizationService.InstrumentUnavailable.class);
        assertThat(payments.findByTransactionId("wallet-invalid")).isEmpty();
    }

    @Test
    void newKeyRestoresInitialOtpDecisionEvenAfterCancellation() {
        UUID account = fundedCard();
        var initial = authorize("otp-replay", PaymentChannel.ONLINE);
        transactions.executeWithoutResult(status -> payments.findByTransactionId("otp-replay").orElseThrow()
                .markCancelled(PaymentDecisionReason.ISSUER_TIMEOUT, NOW));
        assertThat(authorize("otp-replay", PaymentChannel.ONLINE, 60000, "otp-replay-new-key")).isEqualTo(initial);
        assertThat(initial.reason()).isEqualTo(PaymentDecisionReason.OTP_REQUIRED);
        assertThat(payments.findByTransactionId("otp-replay").orElseThrow().getStatus()).isEqualTo(PaymentStatus.ANNULEE);
        assertThat(available(account)).isEqualByComparingTo("1000");
    }

    @Test
    void httpRequestReplaysOriginalDecisionWithoutAnotherReservation() throws Exception {
        UUID account = fundedCard();
        var controller = new PaymentAuthorizationController(authorizations,
                Optional.of(new PaymentBusinessCalendar("UTC", "00:00")));
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new ma.cartati.issuer.exception.IssuerExceptionHandler()).build();
        var principal = org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(
                new PaymentAuthorizationController.SwitchPrincipal("test-switch"), null, java.util.List.of());
        String body = """
                {"transactionId":"http-buy","amount":50001,"currency":"MAD","merchantId":"shop",
                 "channel":"TERMINAL","bin":"12345678","last4":"1234","encryptedCardData":"test-envelope",
                 "encryptionKeyId":"test-key"}
                """;
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/authorizations")
                .principal(principal).contentType("application/json").content(body)
                .header("Idempotency-Key", "http-test-request-1").header("X-Correlation-ID", "http-test");
        var response = mvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsString()).contains("AUTORISEE").doesNotContain("test-envelope");
        assertThat(mvc.perform(request).andReturn().getResponse().getContentAsString())
                .isEqualTo(response.getContentAsString());
        request.with(r -> { r.removeHeader("Idempotency-Key"); r.addHeader("Idempotency-Key", "http-test-request-2"); return r; });
        var retry = mvc.perform(request).andReturn().getResponse();
        assertThat(retry.getStatus()).isEqualTo(200);
        assertThat(retry.getContentAsString()).isEqualTo(response.getContentAsString());
        assertThat(mvc.perform(request.content(body.replace("50001", "50002"))).andReturn()
                .getResponse().getStatus()).isEqualTo(409);
        assertThat(available(account)).isEqualByComparingTo("499.99");
        var cardId = payments.findByTransactionId("http-buy").orElseThrow().getCardId();
        assertThat(jdbc.queryForList("SELECT reserved_amount FROM limit_usages WHERE card_id=?",
                BigDecimal.class, cardId)).hasSize(2).allSatisfy(amount -> assertThat(amount).isEqualByComparingTo("500.01"));
    }

    @Test
    @EnabledIfSystemProperty(named = "cfl77.mailpit.tests", matches = "true")
    void confirmOnlinePaymentFromMailpitOnce() throws Exception {
        UUID account = fundedCard();
        var controller = new PaymentAuthorizationController(authorizations,
                Optional.of(new PaymentBusinessCalendar("UTC", "00:00")));
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new ma.cartati.issuer.exception.IssuerExceptionHandler()).build();
        var principal = org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(
                new PaymentAuthorizationController.SwitchPrincipal("test-switch"), null, java.util.List.of());
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/authorizations")
                .principal(principal).contentType("application/json")
                .header("Idempotency-Key", "mailpit-authorization-1").header("X-Correlation-ID", "mailpit-test")
                .content("""
                        {"transactionId":"mailpit-online","amount":50001,"currency":"MAD","merchantId":"shop",
                         "channel":"ONLINE","bin":"12345678","last4":"1234","encryptedCardData":"test-envelope",
                         "encryptionKeyId":"test-key"}
                        """);
        try (var inbox = new ma.cartati.issuer.payment.service.MailpitFixture()) {
            inbox.start();
            delivery.smtp = inbox.sender();
            for (int i = 0; i < 2; i++) {
                var pending = mvc.perform(request).andReturn().getResponse();
                assertThat(pending.getStatus()).isEqualTo(200);
                assertThat(pending.getContentAsString()).contains("EN_ATTENTE", "OTP_REQUIRED");
                assertThat(available(account)).isEqualByComparingTo("1000");
            }
            var messages = inbox.messages();
            assertThat(messages.size()).isEqualTo(1);
            var code = java.util.regex.Pattern.compile("\\b[0-9]{6}\\b").matcher(inbox.body(messages.path(0)));
            assertThat(code.find()).isTrue();
            var confirm = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .post("/api/authorizations/mailpit-online/otp").principal(principal)
                    .header("Idempotency-Key", "mailpit-confirmation-1").header("X-Correlation-ID", "mailpit-test")
                    .contentType("application/json").content("{\"otp\":\"" + code.group() + "\"}");
            for (int i = 0; i < 2; i++) {
                var approved = mvc.perform(confirm).andReturn().getResponse();
                assertThat(approved.getStatus()).isEqualTo(200);
                assertThat(approved.getContentAsString()).contains("AUTORISEE");
                assertThat(available(account)).isEqualByComparingTo("499.99");
            }
        } finally {
            delivery.smtp = null;
        }
    }

    @Test
    void otpRetryDoesNotSendTwiceOrReserveTwice() {
        UUID account = fundedCard();
        int sent = delivery.sent;
        var initial = authorize("online-confirm", PaymentChannel.ONLINE);
        assertThat(authorize("online-confirm", PaymentChannel.ONLINE)).isEqualTo(initial);
        assertThat(delivery.sent).isEqualTo(sent + 1);
        var payment = payments.findByTransactionId("online-confirm").orElseThrow();
        var challenge = challenges.findByPaymentTransactionId(payment.getId()).orElseThrow();
        assertThat(challenge.getExpiresAt()).isEqualTo(NOW.plusSeconds(180));
        assertThat(challenge.getMaxAttempts()).isEqualTo(3);
        var approved = confirm("online-confirm", "success", false);
        assertThat(approved.status()).isEqualTo(PaymentStatus.AUTORISEE);
        assertThat(confirm("online-confirm", "success", false)).isEqualTo(approved);
        assertThatThrownBy(() -> confirm("online-confirm", "reuse", false))
                .isInstanceOf(PaymentOtpService.Conflict.class);
        assertThat(available(account)).isEqualByComparingTo("400");
        assertThat(challenges.findByPaymentTransactionId(payment.getId()).orElseThrow().getStatus())
                .isEqualTo(OtpChallengeStatus.VERIFIED);
    }

    private DecisionResponse confirm(String id, String attempt, boolean wrong) {
        char[] digits = delivery.current.clone();
        if (wrong) {
            digits[0] = digits[0] == '0' ? '1' : '0';
        }
        return authorizations.confirmOtp(id, new OtpRequest(digits), "test-switch", "otp-attempt-" + id + "-" + attempt,
                new PaymentBusinessCalendar("UTC", "00:00"));
    }

    @Test
    void onlyDistinctAttemptsCountAndThirdErrorRefusesPayment() {
        UUID account = fundedCard();
        var waiting = authorize("online-wrong", PaymentChannel.ONLINE);
        assertThat(confirm("online-wrong", "first", true)).isEqualTo(waiting);
        assertThat(confirm("online-wrong", "first", true)).isEqualTo(waiting);
        assertThat(confirm("online-wrong", "second", true)).isEqualTo(waiting);
        var decision = confirm("online-wrong", "third", true);
        assertThat(decision.status()).isEqualTo(PaymentStatus.REFUSEE);
        assertThat(decision.reason()).isEqualTo(PaymentDecisionReason.INVALID_OTP);
        var payment = payments.findByTransactionId("online-wrong").orElseThrow();
        var challenge = challenges.findByPaymentTransactionId(payment.getId()).orElseThrow();
        assertThat(challenge.getAttemptCount()).isEqualTo(3);
        assertThat(challenge.getStatus()).isEqualTo(OtpChallengeStatus.EXHAUSTED);
        assertThatThrownBy(() -> confirm("online-wrong", "fourth", false))
                .isInstanceOf(PaymentOtpService.Conflict.class);
        assertThat(available(account)).isEqualByComparingTo("1000");
    }

    @Test
    void otpRechecksAvailableBalanceAfterCompetingPurchase() {
        UUID account = fundedCard();
        authorize("otp-funds", PaymentChannel.ONLINE);
        authorize("other-purchase", PaymentChannel.TERMINAL);
        assertThat(confirm("otp-funds", "valid", false).reason()).isEqualTo(PaymentDecisionReason.INSUFFICIENT_FUNDS);
        assertThat(available(account)).isEqualByComparingTo("400");
    }

    @Test
    void deliveryFailureRollsBackAndAllowsRetry() {
        fundedCard();
        delivery.fail = true;
        try {
            assertThatThrownBy(() -> authorize("otp-delivery", PaymentChannel.ONLINE))
                    .isInstanceOf(IllegalStateException.class).hasMessage("Payment OTP delivery unavailable");
        } finally {
            delivery.fail = false;
        }
        assertThat(payments.findByTransactionId("otp-delivery")).isEmpty();
        assertThat(authorize("otp-delivery", PaymentChannel.ONLINE).reason())
                .isEqualTo(PaymentDecisionReason.OTP_REQUIRED);
    }

    @Test
    void concurrentOtpSubmissionsCanOnlyAuthorizeOnce() throws Exception {
        UUID account = fundedCard();
        authorize("otp-concurrent", PaymentChannel.ONLINE);
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var attempts = java.util.List.of("left", "right").stream().map(key -> pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                try {
                    return confirm("otp-concurrent", key, false).status().name();
                } catch (PaymentOtpService.Conflict conflict) {
                    return "CONFLICT";
                }
            })).toList();
            assertThat(java.util.List.of(attempts.getFirst().get(30, TimeUnit.SECONDS),
                    attempts.getLast().get(30, TimeUnit.SECONDS))).containsExactlyInAnyOrder("AUTORISEE", "CONFLICT");
        }
        assertThat(available(account)).isEqualByComparingTo("400");
    }

    @Test
    void onlineWaitsWithoutHoldingFunds() {
        UUID account = fundedCard();
        var decision = authorize("online", PaymentChannel.ONLINE);
        assertThat(decision.status()).isEqualTo(PaymentStatus.EN_ATTENTE);
        assertThat(decision.reason()).isEqualTo(PaymentDecisionReason.OTP_REQUIRED);
        var payment = payments.findByTransactionId("online").orElseThrow();
        assertThat(reservations.findByPaymentTransactionId(payment.getId())).isEmpty();
        assertThat(available(account)).isEqualByComparingTo("1000");
    }

    private BigDecimal available(UUID account) {
        return transactions.execute(status -> entities.find(BankAccount.class, account).getAvailableBalance());
    }

    @Test
    void rollbackRemovesDecisionReservationUsageAndReplayBeforeRetry() {
        UUID account = fundedCard();
        String id = "rollback-payment";
        var first = transactions.execute(status -> {
            var decision = authorize(id, PaymentChannel.TERMINAL);
            assertThat(decision.status()).isEqualTo(PaymentStatus.AUTORISEE);
            entities.flush();
            var payment = payments.findByTransactionId(id).orElseThrow();
            assertThat(reservations.findByPaymentTransactionId(payment.getId())).isPresent();
            assertThat(entities.find(BankAccount.class, account).getAvailableBalance()).isEqualByComparingTo("400");
            status.setRollbackOnly();
            return payment;
        });
        assertThat(payments.findByTransactionId(id)).isEmpty();
        assertThat(reservations.findByPaymentTransactionId(first.getId())).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM limit_usages WHERE card_id=?",
                Long.class, first.getCardId())).isZero();
        assertThat(available(account)).isEqualByComparingTo("1000");
        var retry = authorize(id, PaymentChannel.TERMINAL);
        assertThat(retry.status()).isEqualTo(PaymentStatus.AUTORISEE);
        assertThat(payments.findByTransactionId(id).orElseThrow().getAuthorizationCode())
                .isEqualTo(retry.authorizationCode());
        assertThat(available(account)).isEqualByComparingTo("400");
    }

    @Test
    void concurrentWalletAndTerminalShareTheSameAvailableBalance() throws Exception {
        UUID account = fundedCard();
        var input = wallet("shared-wallet", walletReference(account), "shop", "MAD", 60000);
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var mobile = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return authorizations.authorize(input, "test-switch", "shared-wallet-key",
                        new PaymentBusinessCalendar("UTC", "00:00"));
            });
            var terminal = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return authorize("shared-terminal", PaymentChannel.TERMINAL);
            });
            var results = java.util.List.of(mobile.get(30, TimeUnit.SECONDS), terminal.get(30, TimeUnit.SECONDS));
            assertThat(results).extracting(DecisionResponse::status)
                    .containsExactlyInAnyOrder(PaymentStatus.AUTORISEE, PaymentStatus.REFUSEE);
            assertThat(results).extracting(DecisionResponse::reason).contains(PaymentDecisionReason.INSUFFICIENT_FUNDS);
        }
        assertThat(available(account)).isEqualByComparingTo("400");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM fund_reservations WHERE funding_source_id=?",
                Long.class, account)).isEqualTo(1L);
    }

    @Test
    void simultaneousPrepaidPurchasesCannotSpendTheSameProvision() throws Exception {
        var sourceId = prepaid("250.00").getFundingSourceId();
        var results = compete(
                () -> authorize("prepaid-left", PaymentChannel.TERMINAL, 20000, "prepaid-left-key"),
                () -> authorize("prepaid-right", PaymentChannel.TERMINAL, 20000, "prepaid-right-key"));
        assertThat(results).extracting(DecisionResponse::status)
                .containsExactlyInAnyOrder(PaymentStatus.AUTORISEE, PaymentStatus.REFUSEE);
        var refused = results.stream().filter(r -> r.status() == PaymentStatus.REFUSEE).findFirst().orElseThrow();
        assertThat(refused.reason()).isEqualTo(PaymentDecisionReason.INSUFFICIENT_FUNDS);
        assertThat(reservations.findByPaymentTransactionId(
                payments.findByTransactionId(refused.transactionId()).orElseThrow().getId())).isEmpty();
        assertSourceBalances(sourceId, "250", "200", "50");
        var accepted = results.stream().filter(r -> r.status() == PaymentStatus.AUTORISEE).findFirst().orElseThrow();
        assertThat(reverse(accepted.transactionId(), "prepaid-release-key").status()).isEqualTo(PaymentStatus.ANNULEE);
        assertSourceBalances(sourceId, "250", "0", "250");
    }

    @Test
    void distinctCaptureAndReversalOnSameSourcePreserveBothEffects() throws Exception {
        var account = fundedCard();
        authorize("shared-debit", PaymentChannel.TERMINAL);
        authorize("shared-release", PaymentChannel.TERMINAL, 30000, "shared-release-key");
        assertSourceBalances(account, "1000", "900", "100");
        var results = compete(() -> capture("shared-debit"),
                () -> reverse("shared-release", "shared-reversal-key"));
        assertThat(results).extracting(DecisionResponse::status)
                .containsExactly(PaymentStatus.CAPTUREE, PaymentStatus.ANNULEE);
        assertSourceBalances(account, "400", "0", "400");
        assertThat(jdbc.queryForList("SELECT transaction_id FROM ledger_entries WHERE funding_source_id=?",
                String.class, account)).containsExactly("shared-debit");
        var payment = payments.findByTransactionId("shared-debit").orElseThrow();
        var calendar = new PaymentBusinessCalendar("UTC", "00:00");
        for (var period : LimitPeriod.values()) {
            var start = calendar.window(period, NOW).start();
            var usage = usages.findByCardIdAndPeriodTypeAndPeriodStart(payment.getCardId(), period, start).orElseThrow();
            assertThat(usage.getReservedAmount()).isZero();
            assertThat(usage.getCapturedAmount()).isEqualByComparingTo("600");
        }
    }

    @Test
    void failedCaptureRollsBackWithoutLosingConcurrentReservation() throws Exception {
        var account = fundedCard();
        String id = "failed-debit";
        authorize(id, PaymentChannel.TERMINAL);
        var calendar = new PaymentBusinessCalendar("UTC", "00:00");
        var results = compete(() -> {
            // Fail after the debit has been flushed, while updating the daily limit.
            assertThatThrownBy(() -> captures.capture(id, new CaptureRequest("capture-" + id, 60000, "MAD"),
                    "test-switch", "capture-key-" + id,
                    (period, time) -> calendar.window(period, time.minusSeconds(86400))))
                    .isInstanceOf(IllegalStateException.class).hasMessage("Missing reserved limit usage");
            return DecisionResponse.from(payments.findByTransactionId(id).orElseThrow());
        }, () -> authorize("cfl82-parallel-hold", PaymentChannel.TERMINAL, 40000, "cfl82-parallel-hold-key"));
        assertThat(results).extracting(DecisionResponse::status)
                .containsExactly(PaymentStatus.AUTORISEE, PaymentStatus.AUTORISEE);
        assertSourceBalances(account, "1000", "1000", "0");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE funding_source_id=?",
                Long.class, account)).isZero();
        assertThat(capture(id).status()).isEqualTo(PaymentStatus.CAPTUREE);
        assertSourceBalances(account, "400", "400", "0");
    }

    private void assertSourceBalances(UUID sourceId, String booked, String reserved, String available) {
        var source = sources.findById(sourceId).orElseThrow();
        assertThat(source.getBookedBalance()).isEqualByComparingTo(booked);
        assertThat(source.getReservedAmount()).isEqualByComparingTo(reserved);
        assertThat(source.getAvailableBalance()).isEqualByComparingTo(available);
        var active = jdbc.queryForObject("""
                SELECT COALESCE(SUM(amount), 0) FROM fund_reservations
                WHERE funding_source_id=? AND status='ACTIVE'
                """, BigDecimal.class, sourceId);
        assertThat(source.getReservedAmount()).isEqualByComparingTo(active);
    }

    @Test
    void parallelAuthorizationsCannotOverspend() throws Exception {
        UUID account = fundedCard();
        var decisions = concurrent("first-buy", "second-buy");
        assertThat(decisions).extracting(DecisionResponse::status)
                .containsExactlyInAnyOrder(PaymentStatus.AUTORISEE, PaymentStatus.REFUSEE);
        assertThat(decisions).extracting(DecisionResponse::reason).contains(PaymentDecisionReason.INSUFFICIENT_FUNDS);
        assertThat(available(account)).isEqualByComparingTo("400");
    }

    @Test
    void parallelReplayWithDifferentKeysReservesOnce() throws Exception {
        UUID account = fundedCard();
        var decisions = concurrent("parallel-retry", "parallel-retry", "parallel-retry-new-key");
        assertThat(decisions.getFirst().status()).isEqualTo(PaymentStatus.AUTORISEE);
        assertThat(decisions.getLast()).isEqualTo(decisions.getFirst());
        assertThat(available(account)).isEqualByComparingTo("400");
    }

    @Test
    void parallelReplayReservesOnce() throws Exception {
        UUID account = fundedCard();
        var decisions = concurrent("same-buy", "same-buy");
        assertThat(decisions.getFirst().status()).isEqualTo(PaymentStatus.AUTORISEE);
        assertThat(decisions.getLast()).isEqualTo(decisions.getFirst());
        var payment = payments.findByTransactionId("same-buy").orElseThrow();
        assertThat(reservations.findByPaymentTransactionId(payment.getId())).isPresent();
        assertThat(available(account)).isEqualByComparingTo("400");
    }

    private java.util.List<DecisionResponse> concurrent(String first, String second) throws Exception {
        return concurrent(first, second, "test-authorization-" + second);
    }

    private java.util.List<DecisionResponse> concurrent(String first, String second, String secondKey) throws Exception {
        return compete(() -> authorize(first, PaymentChannel.TERMINAL),
                () -> authorize(second, PaymentChannel.TERMINAL, 60000, secondKey));
    }

    private java.util.List<DecisionResponse> compete(java.util.concurrent.Callable<DecisionResponse> first,
                                                     java.util.concurrent.Callable<DecisionResponse> second) throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var left = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return first.call();
            });
            var right = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return second.call();
            });
            return java.util.List.of(left.get(30, TimeUnit.SECONDS), right.get(30, TimeUnit.SECONDS));
        }
    }
    private static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16")
            .withDatabaseName("issuer_core").withPassword(UUID.randomUUID().toString()).withReuse(false);
    private static final String APP = UUID.randomUUID().toString();
    private static final String OWNER = UUID.randomUUID().toString();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) throws SQLException {
        byte[] testKey = new byte[32];
        new java.security.SecureRandom().nextBytes(testKey);
        properties.add("issuer.payment.otp.key", () -> java.util.Base64.getEncoder().encodeToString(testKey));
        DB.start();
        try (var connection = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("""
                    CREATE ROLE issuer_core_flyway LOGIN PASSWORD '%s';
                    CREATE ROLE issuer_core_app LOGIN PASSWORD '%s';
                    REVOKE ALL ON SCHEMA public FROM PUBLIC;
                    ALTER SCHEMA public OWNER TO issuer_core_flyway;
                    GRANT USAGE ON SCHEMA public TO issuer_core_app;
                    """.formatted(OWNER, APP));
        }
        properties.add("spring.datasource.url", DB::getJdbcUrl);
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.datasource.username", () -> "issuer_core_app");
        properties.add("spring.datasource.password", () -> APP);
        properties.add("spring.flyway.url", DB::getJdbcUrl);
        properties.add("spring.flyway.user", () -> "issuer_core_flyway");
        properties.add("spring.flyway.password", () -> OWNER);
        properties.add("spring.flyway.locations", () -> "classpath:db/migration,classpath:db/postgresql");
        properties.add("spring.flyway.enabled", () -> true);
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @AfterAll
    static void stop() { DB.stop(); }

    @Autowired private OtpChallengeRepository challenges;
    @Autowired private ReversalRepository reversals;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManager entities;
    @Autowired private TransactionTemplate transactions;
    @Autowired private PaymentTransactionRepository payments;

    @Test
    void enforcesSingleChallengeAndImmutableEarlyReversal() {
        var payment = newPayment();
        payment.requireOtp();
        var start = payment.getCreatedAt();
        transactions.executeWithoutResult(s -> {
            payments.save(payment);
            entities.flush();
            challenges.save(new OtpChallenge(payment, new byte[32], "test-version", 2, start, start.plusSeconds(20)));
            reversals.save(Reversal.early("early", "op", PaymentDecisionReason.ISSUER_TIMEOUT, start));
        });
        transactions.executeWithoutResult(s -> challenges.findByPaymentTransactionId(payment.getId()).orElseThrow()
                .recordAttempt(payment, new byte[32], start));
        assertThat(challenges.findByPaymentTransactionId(payment.getId()).orElseThrow().getStatus())
                .isEqualTo(OtpChallengeStatus.VERIFIED);
        assertThatThrownBy(() -> transactions.executeWithoutResult(s -> {
            challenges.save(new OtpChallenge(payment, new byte[32], "test-version", 2, start, start.plusSeconds(20)));
            entities.flush();
        })).rootCause().isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("23505"));
        assertThat(reversals.findByTransactionId("early").orElseThrow().getPaymentTransactionId()).isNull();
        assertThatThrownBy(() -> jdbc.update("UPDATE reversals SET operation_id='changed'"))
                .rootCause().isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("42501"));
    }

    private PaymentTransaction newPayment() {
        return new PaymentTransaction(UUID.randomUUID().toString(), BigDecimal.ONE, "MAD", PaymentChannel.ONLINE, "shop", Instant.now());
    }

    @Test
    void applicationRoleCanFlushHibernateUpdatesButCannotOverwriteIntentOrDelete() {
        assertThat(jdbc.queryForObject("select current_user", String.class)).isEqualTo("issuer_core_app");
        var payment = transactions.execute(s -> payments.save(newPayment()));
        transactions.executeWithoutResult(s -> payments.findById(payment.getId()).orElseThrow().refuse(PaymentDecisionReason.CARD_EXPIRED));
        var stored = payments.findById(payment.getId()).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(PaymentStatus.REFUSEE);
        assertThat(stored.getVersion()).isGreaterThan(payment.getVersion());
        for (String sql : new String[]{
                "UPDATE payment_transactions SET amount = 2 WHERE id = ?",
                "UPDATE payment_transactions SET transaction_id = 'other' WHERE id = ?",
                "DELETE FROM payment_transactions WHERE id = ?"}) {
            assertThatThrownBy(() -> jdbc.update(sql, payment.getId()))
                    .rootCause().isInstanceOfSatisfying(SQLException.class,
                            e -> assertThat(e.getSQLState()).isEqualTo("42501"));
        }
    }

    @Test
    void persistsOtpThenEarlyCancellationAndRejectsDuplicateExternalId() {
        var payment = transactions.execute(s -> payments.save(newPayment()));
        String id = payment.getTransactionId();
        transactions.executeWithoutResult(s -> payments.findByTransactionId(id).orElseThrow().requireOtp());
        var pending = payments.findByTransactionId(id).orElseThrow();
        assertThat(pending.getDecisionReason()).isEqualTo(PaymentDecisionReason.OTP_REQUIRED);
        transactions.executeWithoutResult(s -> payments.findByTransactionId(id).orElseThrow()
                .markCancelled(PaymentDecisionReason.ISSUER_TIMEOUT, payment.getCreatedAt()));
        var cancelled = payments.findByTransactionId(id).orElseThrow();
        assertThat(cancelled.getStatus()).isEqualTo(PaymentStatus.ANNULEE);
        assertThat(cancelled.getAuthorizedAt()).isNull();
        assertThat(cancelled.getDecisionReason()).isEqualTo(PaymentDecisionReason.ISSUER_TIMEOUT);
        assertThatThrownBy(() -> transactions.executeWithoutResult(s -> {
            payments.save(new PaymentTransaction(id, BigDecimal.TEN, "MAD", PaymentChannel.MOBILE_WALLET,
                    "another-shop", Instant.now()));
            entities.flush();
        })).rootCause().isInstanceOfSatisfying(SQLException.class,
                e -> assertThat(e.getSQLState()).isEqualTo("23505"));
    }

    @Test
    void rejectsInvalidStatesAndFractionalCents() {
        var payment = transactions.execute(s -> payments.save(newPayment()));
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO payment_transactions (id, transaction_id, amount, currency, channel, merchant_id, status, created_at, version)
                VALUES (?, 'fraction', 1.001, 'MAD', 'ONLINE', 'shop', 'EN_ATTENTE', now(), 0)
                """, UUID.randomUUID())).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE payment_transactions SET status='ANNULEE', cancelled_at=now() WHERE id=?
                """, payment.getId())).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE payment_transactions SET status='CAPTUREE' WHERE id=?
                """, payment.getId())).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE payment_transactions SET card_id=?, funding_source_id=? WHERE id=?
                """, UUID.randomUUID(), UUID.randomUUID(), payment.getId()))
                .rootCause().isInstanceOfSatisfying(SQLException.class,
                        e -> assertThat(e.getSQLState()).isEqualTo("23503"));
    }

    @Test
    void rejectsStaleUpdateAndRollsBackFlushedInsert() {
        var stale = transactions.execute(s -> payments.save(newPayment()));
        transactions.executeWithoutResult(s -> payments.findById(stale.getId()).orElseThrow().refuse(PaymentDecisionReason.CARD_BLOCKED));
        stale.refuse(PaymentDecisionReason.INVALID_OTP);
        assertThatThrownBy(() -> transactions.executeWithoutResult(s -> payments.save(stale)))
                .isInstanceOf(ObjectOptimisticLockingFailureException.class);
        assertThat(payments.findById(stale.getId()).orElseThrow().getDecisionReason()).isEqualTo(PaymentDecisionReason.CARD_BLOCKED);
        var other = newPayment();
        transactions.executeWithoutResult(s -> {
            payments.save(other);
            entities.flush();
            s.setRollbackOnly();
        });
        assertThat(payments.findById(other.getId())).isEmpty();
    }
}
