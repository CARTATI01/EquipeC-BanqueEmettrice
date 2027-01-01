package ma.cartati.issuer.identity.service;

import static ma.cartati.issuer.identity.enums.IdentityStatus.REJECTED;
import static ma.cartati.issuer.identity.enums.IdentityStatus.VERIFIED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;
import ma.cartati.issuer.ledger.repository.LedgerEntryRepository;
import ma.cartati.issuer.ledger.service.LedgerEntryService;
import ma.cartati.issuer.card.entity.Card;
import ma.cartati.issuer.card.entity.CardLimitPolicy;
import ma.cartati.issuer.card.entity.CardPanFingerprint;
import ma.cartati.issuer.card.entity.CardPanProtection;
import ma.cartati.issuer.card.entity.ClassicCard;
import ma.cartati.issuer.card.entity.PrepaidBalance;
import ma.cartati.issuer.card.entity.PrepaidCard;
import ma.cartati.issuer.card.entity.VirtualCard;
import ma.cartati.issuer.card.enums.CardType;
import ma.cartati.issuer.card.enums.IdentificationLevel;
import ma.cartati.issuer.card.repository.CardLimitPolicyRepository;
import ma.cartati.issuer.card.repository.CardPanRepository;
import ma.cartati.issuer.card.security.PanCiphertext;
import ma.cartati.issuer.card.security.PanProtection;
import ma.cartati.issuer.card.security.PanManifestFixture;
import ma.cartati.issuer.card.security.PanCryptographyConfiguration;
import ma.cartati.issuer.card.service.CardPanAttribution;
import ma.cartati.issuer.card.service.PanGenerator;
import ma.cartati.issuer.card.service.PanLuhn;
import ma.cartati.issuer.deposit.repository.DepositRepository;
import ma.cartati.issuer.deposit.service.DepositService;
import ma.cartati.issuer.deposit.service.DepositRejection;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.spec.SecretKeySpec;
import ma.cartati.issuer.account.entity.BankAccount;
import ma.cartati.issuer.account.controller.BankAccountController;
import ma.cartati.issuer.exception.IssuerExceptionHandler;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ma.cartati.issuer.account.enums.AccountBlockReason;
import ma.cartati.issuer.account.enums.AccountClosureReason;
import ma.cartati.issuer.account.enums.AccountUnblockReason;
import ma.cartati.issuer.account.repository.BankAccountNumberGenerator;
import ma.cartati.issuer.account.repository.BankAccountRepository;
import ma.cartati.issuer.account.service.AccountOpeningAccess;
import ma.cartati.issuer.account.service.BankAccountConfiguration;
import ma.cartati.issuer.account.service.BankAccountConsultation;
import ma.cartati.issuer.account.service.BankAccountClosure;
import ma.cartati.issuer.account.service.ClosedAccount;
import ma.cartati.issuer.account.service.ClosureCheckResult;
import ma.cartati.issuer.account.service.LinkedCardClosureCheck;
import ma.cartati.issuer.account.service.PendingOperationClosureCheck;
import ma.cartati.issuer.account.service.AccountView;
import ma.cartati.issuer.account.service.BankAccountReadException;
import ma.cartati.issuer.account.service.BankAccountService;
import ma.cartati.issuer.account.service.BankAccountStatusOperations;
import ma.cartati.issuer.account.service.AccountStatusChange;
import ma.cartati.issuer.account.service.AccountStatusException;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.audit.enums.AuditBusinessReason;
import ma.cartati.issuer.audit.enums.AuditActorRole;
import ma.cartati.issuer.audit.enums.AuditOutcome;
import ma.cartati.issuer.audit.enums.AuditReasonCode;
import ma.cartati.issuer.audit.enums.AuditResourceType;
import ma.cartati.issuer.audit.repository.AuditEventFilter;
import ma.cartati.issuer.audit.repository.AuditEventRepository;
import ma.cartati.issuer.audit.service.AuditActorContext;
import ma.cartati.issuer.audit.service.AuditClockConfiguration;
import ma.cartati.issuer.audit.service.AuditEventReader;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.funding.entity.FundingSource;
import ma.cartati.issuer.funding.enums.FundingSourceStatus;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.idempotency.service.IdempotencyService.IdempotencyConflictException;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Request;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Response;
import ma.cartati.issuer.identity.dto.response.IdentityResponse;
import ma.cartati.issuer.identity.entity.IdentityVerification;
import ma.cartati.issuer.identity.enums.IdentityStatus;
import ma.cartati.issuer.identity.mapper.IdentityMapper;
import ma.cartati.issuer.identity.repository.IdentityVerificationRepository;
import ma.cartati.issuer.identity.service.AuthenticatedIdentityContext.Actor;
import ma.cartati.issuer.identity.service.IdentityVerificationService.DecisionConflictException;
import ma.cartati.issuer.integration.UserServiceClient.UserProfile;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.AdditionalAnswers;
import org.postgresql.util.PSQLException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.PostgreSQLContainer;

@EnabledIfSystemProperty(named = "cfl33.postgres.tests", matches = "true")
@DataJpaTest(properties = "logging.level.ma.cartati.issuer.common.UniqueConstraint=DEBUG")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Import({IdentityVerificationPostgresTests.ConcurrentReadsConfiguration.class, IdempotencyService.class,
        BankAccountNumberGenerator.class, AuditActorContext.class, AuditClockConfiguration.class,
        AuditEventWriter.class, AuditEventReader.class, AuditEventRepository.class,
        BankAccountService.class, BankAccountConfiguration.class, BankAccountConsultation.class,
        BankAccountStatusOperations.class, BankAccountClosure.class, LedgerEntryRepository.class, LedgerEntryService.class,
        DepositRepository.class, DepositService.class, CardPanRepository.class, PanCryptographyConfiguration.class,
        ma.cartati.issuer.card.recharge.RechargeRepository.class, ma.cartati.issuer.card.recharge.RechargeService.class,
        ma.cartati.issuer.card.service.CardConsultation.class, ma.cartati.issuer.card.service.CardOppositionService.class,
        ma.cartati.issuer.card.repository.CardOppositionRepository.class,
        ma.cartati.issuer.card.service.CardClosureService.class, ma.cartati.issuer.card.repository.CardClosureRepository.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@ExtendWith(OutputCaptureExtension.class)
class IdentityVerificationPostgresTests {

    private static final Instant NOW = Instant.parse("2026-12-20T12:00:00Z");
    private static final String KEY = "identity-test-key";
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16")
            .withDatabaseName("issuer_core")
            .withPassword(UUID.randomUUID().toString())
            .withCommand("postgres", "-c", "fsync=on")
            .withTmpFs(Map.of("/var/lib/postgresql/data", "rw"))
            .withReuse(false);
    private static final String APP_PASSWORD = UUID.randomUUID().toString();
    private static final String FLYWAY_PASSWORD = UUID.randomUUID().toString();
    private static final UUID PAN_GENERATION = UUID.randomUUID();
    private static final UUID PAN_AES = UUID.randomUUID();
    private static final UUID PAN_HMAC_PRIMARY = UUID.randomUUID();
    private static final UUID PAN_HMAC_SECONDARY = UUID.randomUUID();
    private static final UUID CVV_VERSION = UUID.randomUUID();
    private static final UUID NEXT_CVV_VERSION = UUID.randomUUID();
    private static final String PAN_ENV = "test-local";
    private static final java.security.KeyPair PAN_SIGNER = PanManifestFixture.signer();

    @MockitoBean
    private PanGenerator panGenerator;

    @Autowired
    private CardPanAttribution panAttribution;

    @Autowired
    private IdentityVerificationRepository repository;

    @Autowired
    private IdentityVerificationDecisionWriter writer;

    @Autowired
    private IdempotencyService idempotency;

    @Autowired
    private ConcurrentReads reads;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private FundingSourceRepository fundingSources;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private BankAccountRepository accounts;

    @Autowired
    private BankAccountNumberGenerator numbers;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private AuditEventWriter auditWriter;

    @Autowired
    private AuditEventReader auditReader;

    @Autowired
    private BankAccountService bankAccounts;

    @Autowired
    private LedgerEntryService ledger;

    @Autowired
    private CardLimitPolicyRepository cardPolicies;

    @Autowired
    private ma.cartati.issuer.card.repository.CardRevealRequestRepository revealRequests;

    @Autowired
    private org.springframework.context.ApplicationContext revealContext;

    @Test
    void revealsEachProductOnceWithTheApplicationRole(CapturedOutput output) throws Exception {
        provisionPanPolicy();
        UUID agent = UUID.randomUUID();
        UUID holder = verifiedOpeningClient(agent);
        UUID account = fundedVirtualAccount(holder);
        allowOpening(agent, holder);
        var clock = Clock.systemUTC();
        var issuance = new ma.cartati.issuer.card.service.CardIssuanceService(openingAccess, fundingSources,
                repository, cardPolicies, panAttribution, classicIdempotency, auditWriter, cardVerification,
                prepaidBalances, new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules(), clock, 5);
        var sequence = new AtomicInteger(30991);
        when(panGenerator.generateCandidateBytes()).thenAnswer(i ->
                candidate(sequence.getAndIncrement()).getBytes(StandardCharsets.US_ASCII));
        var ids = new java.util.ArrayList<UUID>();
        asAuditActor(agent, "AGENT", () -> {
            ids.add(issuance.issueClassic(account, "reveal-classic-fixture").id());
            ids.add(issuance.issuePrepaid(holder, IdentificationLevel.VERIFIED, "reveal-prepaid-fixture").id());
        });
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(
                new AccountOpeningAccess.Actor(holder, "CLIENT", "ACTIVE")));
        asAuditActor(holder, "CLIENT", () -> ids.add(issuance.issueVirtual(
                account, 100, false, clock.instant().plusSeconds(3600), null, "reveal-virtual-fixture").id()));

        var users = org.mockito.Mockito.mock(ma.cartati.issuer.integration.UserServiceClient.class);
        var service = revealService(users, auditWriter, clock);
        asAuditActor(holder, "CLIENT", () -> {
            for (int i = 0; i < ids.size(); i++) {
                UUID card = ids.get(i);
                var ticket = service.create(card);
                var result = service.consume(card, ticket.requestId(), "fictional-bearer", "fictional-password".toCharArray());
                assertThat(result.pan().equals(candidate(30991 + i))).isTrue();
                assertThat(result.cvv().matches("[0-9]{3}")).isTrue();
                assertThat(result.toString()).isEqualTo("Details[redacted]");
                assertThatThrownBy(() -> service.consume(card, ticket.requestId(),
                        "fictional-bearer", "fictional-password".toCharArray()))
                        .hasMessage("CARD_REVEAL_REQUEST_UNUSABLE");
                assertThat(jdbc.queryForList("SELECT * FROM public.read_reveal_pan(?, ?)",
                        ticket.requestId(), holder)).isEmpty();
            }
            var fourth = service.create(ids.getFirst());
            assertThatThrownBy(() -> service.consume(ids.getFirst(), fourth.requestId(),
                    "fictional-bearer", "fictional-password".toCharArray())).hasMessage("CARD_REVEAL_RATE_LIMITED");
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE actor_id = ? AND action = 'CARD_REVEAL'",
                Integer.class, holder)).isEqualTo(3);
        assertThat(output.getAll()).doesNotContain("fictional-password", candidate(30991), candidate(30992), candidate(30993));
    }

    private ma.cartati.issuer.card.service.CardRevealService revealService(
            ma.cartati.issuer.integration.UserServiceClient users, AuditEventWriter writer, Clock clock) {
        return new ma.cartati.issuer.card.service.CardRevealService(openingAccess, issuanceCards, fundingSources,
                revealRequests, jdbc, users, revealContext.getBeanProvider(
                        ma.cartati.issuer.card.security.PanCryptography.class), revealContext.getBeanProvider(
                        ma.cartati.issuer.card.security.CardVerificationService.class), writer, clock, transactionManager);
    }

    @Test
    void revealAttemptsSurviveFailedLoginAndAuditRollbackWhileExpiredAndForeignRequestsAreRejected() throws Exception {
        provisionPanPolicy();
        UUID agent = UUID.randomUUID();
        UUID holder = verifiedOpeningClient(agent);
        UUID account = classicAccount(holder, "ACTIVE");
        allowOpening(agent, holder);
        when(panGenerator.generateCandidateBytes()).thenAnswer(i -> candidate(30994).getBytes(StandardCharsets.US_ASCII));
        var issuance = classicIssuance();
        var card = new AtomicReference<UUID>();
        asAuditActor(agent, "AGENT", () -> card.set(issuance.issueClassic(account, "reveal-rollback-fixture").id()));

        var users = org.mockito.Mockito.mock(ma.cartati.issuer.integration.UserServiceClient.class);
        var service = revealService(users, auditWriter, Clock.systemUTC());
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(holder, "ADMIN")));
        assertThatThrownBy(() -> service.create(card.get())).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(UUID.randomUUID(), "CLIENT")));
        assertThatThrownBy(() -> service.create(card.get())).hasMessage("CARD_NOT_FOUND");
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(holder, "CLIENT")));

        asAuditActor(holder, "CLIENT", () -> {
            var expired = revealService(users, auditWriter, Clock.offset(Clock.systemUTC(), java.time.Duration.ofMinutes(-3)))
                    .create(card.get());
            assertThatThrownBy(() -> service.consume(card.get(), expired.requestId(), "fictional-bearer", new char[]{'x'}))
                    .hasMessage("CARD_REVEAL_REQUEST_UNUSABLE");
            org.mockito.Mockito.verifyNoInteractions(users);
            var ticket = service.create(card.get());
            org.mockito.Mockito.doThrow(new org.springframework.security.authentication.BadCredentialsException("Refused"))
                    .doNothing().when(users).confirmClientLogin(org.mockito.ArgumentMatchers.eq(holder),
                            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(char[].class));
            assertThatThrownBy(() -> service.consume(card.get(), ticket.requestId(), "fictional-bearer", new char[]{'x'}))
                    .isInstanceOf(org.springframework.security.authentication.BadCredentialsException.class);
            try (var connection = panAdmin(); var statement = connection.createStatement()) {
                statement.execute("REVOKE INSERT ON audit_events FROM issuer_core_app");
                try {
                    assertThatThrownBy(() -> service.consume(card.get(), ticket.requestId(), "fictional-bearer", new char[]{'x'}))
                            .hasMessage("CARD_REVEAL_UNAVAILABLE");
                } finally {
                    statement.execute("GRANT INSERT ON audit_events TO issuer_core_app");
                }
            } catch (java.sql.SQLException failure) {
                throw new AssertionError("Could not change test fixture permissions", failure);
            }
            assertThat(jdbc.queryForObject("SELECT consumed_at IS NULL FROM card_reveal_requests WHERE id = ?",
                    Boolean.class, ticket.requestId())).isTrue();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM card_reveal_attempts WHERE client_id = ?",
                    Integer.class, holder)).isEqualTo(2);
            assertThat(service.consume(card.get(), ticket.requestId(), "fictional-bearer", new char[]{'x'}).pan()
                    .equals(candidate(30994))).isTrue();
        });
    }

    @Test
    void concurrentRevealConsumesOnceAndOppositionDuringLoginPreventsRestitution() throws Exception {
        provisionPanPolicy();
        UUID agent = UUID.randomUUID();
        UUID holder = verifiedOpeningClient(agent);
        UUID account = classicAccount(holder, "ACTIVE");
        allowOpening(agent, holder);
        when(panGenerator.generateCandidateBytes()).thenAnswer(i -> candidate(30995).getBytes(StandardCharsets.US_ASCII));
        var issuance = classicIssuance();
        var card = new AtomicReference<UUID>();
        asAuditActor(agent, "AGENT", () -> card.set(issuance.issueClassic(account, "reveal-concurrency-fixture").id()));
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(holder, "CLIENT")));
        var users = org.mockito.Mockito.mock(ma.cartati.issuer.integration.UserServiceClient.class);
        var admitted = new java.util.concurrent.CyclicBarrier(2);
        org.mockito.Mockito.doAnswer(i -> {
            admitted.await(10, java.util.concurrent.TimeUnit.SECONDS);
            return null;
        }).when(users).confirmClientLogin(org.mockito.ArgumentMatchers.eq(holder), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(char[].class));
        var service = revealService(users, auditWriter, Clock.systemUTC());
        var ticket = service.create(card.get());
        Runnable call = () -> asAuditActor(holder, "CLIENT", () ->
                service.consume(card.get(), ticket.requestId(), "fictional-bearer", new char[]{'x'}));
        try (var workers = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = workers.submit(call);
            var second = workers.submit(call);
            int conflicts = 0;
            for (var outcome : List.of(first, second)) {
                try {
                    outcome.get(15, java.util.concurrent.TimeUnit.SECONDS);
                } catch (java.util.concurrent.ExecutionException failure) {
                    assertThat(failure.getCause()).hasMessage("CARD_REVEAL_REQUEST_UNUSABLE");
                    conflicts++;
                }
            }
            assertThat(conflicts).isEqualTo(1);
        }
        var pending = service.create(card.get());
        org.mockito.Mockito.doAnswer(i -> {
            opposition.oppose(card.get(), ma.cartati.issuer.card.enums.CardOppositionReason.LOST,
                    "reveal-concurrent-opposition");
            return null;
        }).when(users).confirmClientLogin(org.mockito.ArgumentMatchers.eq(holder), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(char[].class));
        asAuditActor(holder, "CLIENT", () -> assertThatThrownBy(() ->
                service.consume(card.get(), pending.requestId(), "fictional-bearer", new char[]{'x'}))
                .hasMessage("CARD_REVEAL_INELIGIBLE"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE resource_id = ? AND action = 'CARD_REVEAL'",
                Integer.class, card.get())).isEqualTo(1);
    }

    @Test
    void selectsFourVersionOnePoliciesAndPreventsApplicationWrites() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM card_limit_policies WHERE revision = 1", Integer.class))
                .isEqualTo(4);
        assertCardPolicy(CardType.CLASSIC, null, "5000.00", "30000.00", null, null);
        assertCardPolicy(CardType.PREPAID, IdentificationLevel.ANONYMOUS, "500.00", "2000.00", "1000.00", null);
        assertCardPolicy(CardType.PREPAID, IdentificationLevel.VERIFIED, "2000.00", "10000.00", "20000.00", null);
        assertCardPolicy(CardType.VIRTUAL, null, "5000.00", "30000.00", null, "5000.00");
        assertThat(cardPolicies.findByTypeAndIdentificationLevelAndRevision(CardType.PREPAID, null, 1)).isEmpty();
        assertThat(cardPolicies.findByTypeAndIdentificationLevelAndRevision(
                CardType.CLASSIC, IdentificationLevel.VERIFIED, 1)).isEmpty();
        assertThat(jdbc.queryForObject("""
                SELECT has_table_privilege(current_user, 'card_limit_policies', 'SELECT')
                   AND NOT has_table_privilege(current_user, 'card_limit_policies', 'INSERT')
                   AND NOT has_table_privilege(current_user, 'card_limit_policies', 'UPDATE')
                   AND NOT has_table_privilege(current_user, 'card_limit_policies', 'DELETE')
                """, Boolean.class)).isTrue();
        for (String sql : List.of(
                "INSERT INTO card_limit_policies SELECT * FROM card_limit_policies",
                "UPDATE card_limit_policies SET daily_cents = 0",
                "DELETE FROM card_limit_policies")) {
            assertThatThrownBy(() -> jdbc.execute(sql)).isInstanceOf(org.springframework.dao.DataAccessException.class)
                    .rootCause().isInstanceOfSatisfying(SQLException.class,
                            failure -> assertThat(failure.getSQLState()).isEqualTo("42501"));
        }
    }

    private void assertCardPolicy(CardType type, IdentificationLevel level, String daily, String monthly,
                                  String provision, String virtual) {
        var policy = cardPolicies.findByTypeAndIdentificationLevelAndRevision(type, level, 1).orElseThrow();
        assertThat(policy.getCurrency().getCurrencyCode()).isEqualTo("MAD");
        assertThat(policy.getDailyLimit()).isEqualTo(new BigDecimal(daily));
        assertThat(policy.getMonthlyLimit()).isEqualTo(new BigDecimal(monthly));
        assertThat(policy.getProvisionMax()).isEqualTo(provision == null ? null : new BigDecimal(provision));
        assertThat(policy.getVirtualBudgetMax()).isEqualTo(virtual == null ? null : new BigDecimal(virtual));
    }

    @Test
    void rejectsInconsistentPolicyRowsEvenForPrivilegedWriters() throws SQLException {
        try (var connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var insert = connection.prepareStatement("""
                     INSERT INTO card_limit_policies
                         (id, card_type, identification_level, policy_scope, revision, daily_cents, monthly_cents)
                     VALUES (?, 'CLASSIC', ?, 'CLASSIC', 2, ?, 100)
                     """)) {
            insert.setObject(1, UUID.randomUUID());
            insert.setString(2, null);
            insert.setLong(3, 101);
            assertThatThrownBy(insert::executeUpdate).isInstanceOfSatisfying(SQLException.class,
                    failure -> assertThat(failure.getSQLState()).isEqualTo("23514"));
            insert.setString(2, "VERIFIED");
            insert.setLong(3, 100);
            assertThatThrownBy(insert::executeUpdate).isInstanceOfSatisfying(SQLException.class,
                    failure -> assertThat(failure.getSQLState()).isEqualTo("23514"));
        }
    }

    @Test
    void cardFoundationsEnforceReferencesAndCatalogPrivileges() throws SQLException {
        provisionPanPolicy();
        UUID policyId = UUID.randomUUID();
        try (var connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var insert = connection.prepareStatement("""
                     INSERT INTO card_limit_policies
                         (id, card_type, policy_scope, revision, daily_cents, monthly_cents)
                     VALUES (?, 'CLASSIC', 'CLASSIC', 99, 123, 987)
                     """)) {
            insert.setObject(1, policyId);
            insert.executeUpdate();
        }
        UUID account = createStatusAccount(false);
        var reference = new TransactionTemplate(transactionManager).execute(status -> {
            var source = accounts.findById(account).orElseThrow();
            var policy = entityManager.find(CardLimitPolicy.class, policyId);
            var classic = new ClassicCard(source, "0001", NOW, java.time.LocalDate.of(2027, 1, 1), policy);
            entityManager.persist(classic);
            entityManager.flush();
            var protectedPan = panCryptography.prepare(classic.getId(), "9504000100000001".getBytes(StandardCharsets.US_ASCII));
            cardPans.insertProtection(protectedPan.protection());
            cardPans.flush();
            protectedPan.fingerprints().forEach(cardPans::insertFingerprint);
            return classic.getCardReference();
        });
        var loaded = new TransactionTemplate(transactionManager).execute(status -> entityManager.createQuery(
                        "SELECT c FROM Card c WHERE c.cardReference = :reference", Card.class)
                .setParameter("reference", reference).getSingleResult());
        assertThat(loaded).isInstanceOf(ClassicCard.class);
        assertThat(loaded.getFundingSourceId()).isEqualTo(account);
        assertThat(loaded.getMaskedPan()).endsWith("0001");
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO cards SELECT ?, card_reference, holder_id, last4, issued_at, expiration_date, card_type,
                    status, policy_id, policy_scope, account_id, prepaid_balance_id, identification_level, expires_at,
                    max_amount_cents, single_use, allowed_merchant_id, version FROM cards WHERE card_reference = ?
                """, UUID.randomUUID(), reference)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE card_limit_policies SET daily_cents = 1 WHERE id = ?", policyId))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(jdbc.queryForObject("""
                SELECT has_table_privilege(current_user, 'card_limit_policies', 'SELECT')
                  AND NOT has_table_privilege(current_user, 'card_limit_policies', 'INSERT')
                  AND NOT has_table_privilege(current_user, 'card_limit_policies', 'DELETE')
                  AND NOT has_table_privilege(current_user, 'cards', 'DELETE')
                """, Boolean.class)).isTrue();
    }

    @Autowired
    private CardPanRepository cardPans;

    @Autowired
    private ma.cartati.issuer.card.security.PanCryptography panCryptography;

    @Test
    void panStorageEnforcesUniquenessAcrossProductsAndAllowsKeyCoexistence(CapturedOutput output) throws SQLException {
        provisionPanPolicy();
        var expected = new HashMap<UUID, PanCiphertext>();
        var nonces = new AtomicInteger();
        var crypto = new PanProtection(key ->
                ByteBuffer.allocate(12).putInt(nonces.incrementAndGet()).array());
        var key = new SecretKeySpec(new byte[32], "AES");
        byte[] fixturePan = "9504000100000001".getBytes(StandardCharsets.US_ASCII);
        byte[] fingerprint = PanProtection.fingerprint(fixturePan, new SecretKeySpec(new byte[32], "HmacSHA256"));
        UUID accountId = createStatusAccount(false);
        var cards = new TransactionTemplate(transactionManager).execute(status -> {
            var account = accounts.findById(accountId).orElseThrow();
            var expiry = java.time.LocalDate.of(2027, 1, 1);
            var classic = new ClassicCard(account, "0001", NOW, expiry,
                    cardPolicies.findByTypeAndIdentificationLevelAndRevision(CardType.CLASSIC, null, 1).orElseThrow());
            var balance = new PrepaidBalance(account.getHolderId());
            entityManager.persist(balance);
            var prepaid = new PrepaidCard(balance, IdentificationLevel.ANONYMOUS,
                    "0001", NOW, expiry, cardPolicies.findByTypeAndIdentificationLevelAndRevision(
                            CardType.PREPAID, IdentificationLevel.ANONYMOUS, 1).orElseThrow());
            var virtual = new VirtualCard(account, account.getHolderId(), "0001", NOW, expiry,
                    cardPolicies.findByTypeAndIdentificationLevelAndRevision(CardType.VIRTUAL, null, 1).orElseThrow(),
                    NOW.plusSeconds(60), BigDecimal.ONE, true, null);
            var products = List.of(classic, prepaid, virtual);
            for (var card : products) {
                entityManager.persist(card);
                entityManager.flush();
                var ciphertext = crypto.encrypt(card.getId(), fixturePan, PAN_AES.toString(), key);
                expected.put(card.getId(), ciphertext);
                cardPans.insertProtection(new CardPanProtection(card.getId(), ciphertext));
                cardPans.flush();
                byte[] distinct = fingerprint.clone();
                distinct[0] ^= (byte) products.indexOf(card);
                cardPans.insertFingerprint(new CardPanFingerprint(card.getId(), PAN_HMAC_PRIMARY.toString(), distinct));
                cardPans.insertFingerprint(new CardPanFingerprint(card.getId(), PAN_HMAC_SECONDARY.toString(), distinct));
            }
            return products.stream().map(Card::getId).toList();
        });
        UUID classic = cards.get(0);
        for (UUID otherProduct : cards.subList(1, cards.size())) {
            assertPanSqlState(() -> insertPanFingerprint(otherProduct, PAN_HMAC_PRIMARY.toString(), fingerprint), "23505");
        }
        byte[] differentFingerprint = fingerprint.clone();
        differentFingerprint[0] = 1;
        assertPanSqlState(() -> insertPanFingerprint(classic, PAN_HMAC_PRIMARY.toString(), differentFingerprint), "23505");
        assertPanSqlState(() -> insertPanFingerprint(classic, PAN_HMAC_PRIMARY.toString(), new byte[31]), "23514");
        assertPanSqlState(() -> insertPanFingerprint(UUID.randomUUID(), PAN_HMAC_PRIMARY.toString(), new byte[32]), "23503");

        String protectionInsert = """
                INSERT INTO card_pan_protections VALUES (?, 1, ?, ?, ?)
                """;
        assertPanSqlState(() -> jdbc.update(protectionInsert, classic, PAN_AES.toString(), new byte[12], new byte[32]), "23505");
        assertPanSqlState(() -> jdbc.update(protectionInsert, UUID.randomUUID(), PAN_AES.toString(), new byte[12], new byte[32]), "23503");
        assertPanSqlState(() -> jdbc.update(protectionInsert, UUID.randomUUID(), PAN_AES.toString(), new byte[11], new byte[32]), "23514");
        assertPanSqlState(() -> jdbc.update(protectionInsert, UUID.randomUUID(), PAN_AES.toString(), new byte[12], new byte[31]), "23514");

        try (var connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var read = connection.prepareStatement("""
                     SELECT format_version, aes_key_id, nonce, ciphertext_and_tag,
                       (SELECT count(*) FROM card_pan_fingerprints f WHERE f.card_id = p.card_id)
                     FROM card_pan_protections p WHERE p.card_id = ?
                     """)) {
            read.setObject(1, classic);
            try (var result = read.executeQuery()) {
                assertThat(result.next()).isTrue();
                assertThat(result.getInt(1)).isEqualTo(1);
                assertThat(result.getString(2)).isEqualTo(PAN_AES.toString());
                assertThat(result.getBytes(3)).isEqualTo(expected.get(classic).nonce());
                assertThat(result.getBytes(4)).isEqualTo(expected.get(classic).ciphertextAndTag());
                var stored = new PanCiphertext(
                        result.getString(2), result.getBytes(3), result.getBytes(4));
                assertThat(crypto.decrypt(classic, stored, key)).isEqualTo(fixturePan);
                assertThat(result.getLong(5)).isEqualTo(2);
            }
            try (var delete = connection.prepareStatement("DELETE FROM card_pan_protections WHERE card_id = ?")) {
                delete.setObject(1, classic);
                assertThatThrownBy(delete::executeUpdate).isInstanceOfSatisfying(SQLException.class,
                        error -> assertThat(error.getSQLState()).isEqualTo("23503"));
            }
        }
        assertThat(output.getAll()).doesNotContain("9504000100000001", "fixture-aes", "fixture-hmac-v1",
                HexFormat.of().formatHex(fingerprint));
    }

    @Test
    void applicationCannotReadChangeOrRemovePanData() {
        for (String table : List.of("card_pan_protections", "card_pan_fingerprints")) {
            assertThat(jdbc.queryForObject("SELECT has_table_privilege(current_user, ?, 'INSERT')",
                    Boolean.class, table)).isTrue();
            for (String statement : List.of("SELECT * FROM ", "DELETE FROM ", "TRUNCATE TABLE ")) {
                assertPanSqlState(() -> jdbc.execute(statement + table), "42501");
            }
            assertPanSqlState(() -> jdbc.execute("UPDATE " + table + " SET card_id = NULL"), "42501");
        }
    }

    private void insertPanFingerprint(UUID card, String version, byte[] fingerprint) {
        jdbc.update("INSERT INTO card_pan_fingerprints (id, card_id, hmac_key_version, fingerprint) VALUES (?,?,?,?)",
                UUID.randomUUID(), card, version, fingerprint);
    }

    private void assertPanSqlState(Runnable statement, String sqlState) {
        assertThatThrownBy(statement::run).isInstanceOf(org.springframework.dao.DataAccessException.class)
                .rootCause().isInstanceOfSatisfying(SQLException.class,
                        error -> assertThat(error.getSQLState()).isEqualTo(sqlState));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"0,true", "1,true", "9,true", "10,false"})
    void panAttributionRetriesOnlyAfterRollbackAndConsumesEveryNonce(int collisions, boolean succeeds,
            CapturedOutput output) throws SQLException {
        provisionPanPolicy();
        UUID seedAccount = createStatusAccount(false);
        UUID account = createStatusAccount(false);
        int prefix = 10000 + 10 * collisions;
        String duplicate = candidate(prefix);
        if (collisions > 0) {
            org.mockito.Mockito.when(panGenerator.generateCandidateBytes())
                    .thenAnswer(invocation -> duplicate.getBytes(StandardCharsets.US_ASCII));
            panAttribution.execute(attempt -> attempt.assign(last4 -> panFixtureCard(seedAccount, last4, CardType.CLASSIC)));
        }
        String fresh = candidate(prefix + 1);
        var calls = new AtomicInteger();
        org.mockito.Mockito.when(panGenerator.generateCandidateBytes()).thenAnswer(invocation ->
                (calls.getAndIncrement() < collisions ? duplicate : fresh).getBytes(StandardCharsets.US_ASCII));
        long before = panNoncePosition();
        java.util.function.Supplier<Card> issue = () -> panAttribution.execute(attempt -> {
            accounts.findById(account).orElseThrow().credit(BigDecimal.ONE);
            return attempt.assign(last4 -> panFixtureCard(account, last4, CardType.VIRTUAL));
        });
        if (succeeds) {
            assertPanRows(issue.get().getId());
        } else {
            assertThatThrownBy(issue::get).hasMessage("Card PAN attribution exhausted").hasNoCause();
        }
        int attempts = succeeds ? collisions + 1 : 10;
        assertThat(calls.get()).isEqualTo(attempts);
        assertThat(panNoncePosition() - before).isEqualTo(attempts);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards WHERE account_id = ?", Integer.class, account))
                .isEqualTo(succeeds ? 1 : 0);
        assertThat(accounts.findById(account).orElseThrow().getBookedBalance())
                .isEqualByComparingTo(succeeds ? new BigDecimal("1001") : new BigDecimal("1000"));
        assertThat(output.getAll()).doesNotContain(duplicate, fresh);
        byte[] fingerprint = PanProtection.fingerprint(duplicate.getBytes(StandardCharsets.US_ASCII),
                new SecretKeySpec(panHmacFixtureKey(), "HmacSHA256"));
        assertThat(output.getAll()).doesNotContain(HexFormat.of().formatHex(fingerprint));
    }

    @Test
    void panAttributionRollsBackAfterUnrelatedFailureAndAllowsReplayBeforeGenerating() throws SQLException {
        provisionPanPolicy();
        UUID account = createStatusAccount(false);
        long before = panNoncePosition();
        String replay = panAttribution.execute(attempt -> "historical");
        assertThat(replay).isEqualTo("historical");
        org.mockito.Mockito.verifyNoInteractions(panGenerator);
        assertThat(panNoncePosition()).isEqualTo(before);

        org.mockito.Mockito.when(panGenerator.generateCandidateBytes())
                .thenAnswer(invocation -> candidate(15000).getBytes(StandardCharsets.US_ASCII));
        var inserted = new java.util.concurrent.atomic.AtomicReference<UUID>();
        assertThatThrownBy(() -> panAttribution.execute(attempt -> {
            var card = attempt.assign(last4 -> panFixtureCard(account, last4, CardType.CLASSIC));
            inserted.set(card.getId());
            jdbc.update("INSERT INTO card_pan_fingerprints VALUES (?, ?, ?, ?)", UUID.randomUUID(),
                    UUID.randomUUID(), "fixture-unrelated", new byte[32]);
            return card;
        })).hasMessage("Card PAN attribution persistence failed").hasNoCause();
        org.mockito.Mockito.verify(panGenerator).generateCandidateBytes();
        assertThat(panNoncePosition() - before).isEqualTo(1L);
        try (var connection = panAdmin(); var statement = connection.prepareStatement("""
                SELECT (SELECT count(*) FROM cards WHERE id = ?)
                     + (SELECT count(*) FROM card_pan_protections WHERE card_id = ?)
                     + (SELECT count(*) FROM card_pan_fingerprints WHERE card_id = ?)
                """)) {
            for (int parameter = 1; parameter <= 3; parameter++) {
                statement.setObject(parameter, inserted.get());
            }
            try (var result = statement.executeQuery()) {
                assertThat(result.next()).isTrue();
                assertThat(result.getInt(1)).isZero();
            }
        }
    }

    @Test
    void concurrentClassicAndPrepaidAttributionUseDifferentPansAfterCollision() throws Exception {
        provisionPanPolicy();
        UUID firstAccount = createStatusAccount(false);
        UUID secondAccount = createStatusAccount(false);
        var firstCalls = ThreadLocal.withInitial(() -> true);
        var candidates = new AtomicInteger(16001);
        var firstCandidates = new CyclicBarrier(2);
        org.mockito.Mockito.when(panGenerator.generateCandidateBytes()).thenAnswer(invocation -> {
            if (firstCalls.get()) {
                firstCalls.set(false);
                firstCandidates.await(10, TimeUnit.SECONDS);
                return candidate(16000).getBytes(StandardCharsets.US_ASCII);
            }
            return candidate(candidates.getAndIncrement()).getBytes(StandardCharsets.US_ASCII);
        });
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var classic = executor.submit(() -> panAttribution.execute(attempt ->
                    attempt.assign(last4 -> panFixtureCard(firstAccount, last4, CardType.CLASSIC))));
            var prepaid = executor.submit(() -> panAttribution.execute(attempt ->
                    attempt.assign(last4 -> panFixtureCard(secondAccount, last4, CardType.PREPAID))));
            Card first = classic.get(20, TimeUnit.SECONDS);
            Card second = prepaid.get(20, TimeUnit.SECONDS);
            assertThat(first.getMaskedPan()).isNotEqualTo(second.getMaskedPan());
            assertPanRows(first.getId());
            assertPanRows(second.getId());
        }
        assertThat(candidates.get()).isEqualTo(16002);
    }

    @Autowired
    private ma.cartati.issuer.card.repository.CardRepository resolutionCards;

    @Test
    void resolvesEachProductWithBothAliasesAndRevalidatesNoDomainState(CapturedOutput output) throws SQLException {
        provisionPanPolicy();
        var resolver = panResolver(PAN_GENERATION, this::verifiedFixtureKey);
        int candidateNumber = 21000;
        for (CardType type : CardType.values()) {
            String pan = candidate(candidateNumber++);
            Card card = issueResolutionCard(type, pan);
            byte[] input = pan.getBytes(StandardCharsets.US_ASCII);
            var result = resolver.resolve(input).orElseThrow();
            assertThat(input).containsOnly(0);
            assertThat(result.cardId()).isEqualTo(card.getId());
            assertThat(result.type()).isEqualTo(type);
            assertThat(result.status()).isEqualTo(card.getStatus());
            assertThat(result.expirationDate()).isEqualTo(card.getExpirationDate());
            assertThat(result.fundingSourceId()).isEqualTo(card.getFundingSourceId());
            assertThat(result.policyId()).isEqualTo(card.getPolicy().getId());
            if (type == CardType.VIRTUAL) {
                assertThat(result.virtual().orElseThrow().expiresAt()).isEqualTo(NOW.plusSeconds(60));
                assertThat(result.virtual().orElseThrow().maxAmount()).isEqualByComparingTo(BigDecimal.ONE);
                assertThat(result.virtual().orElseThrow().singleUse()).isTrue();
            } else {
                assertThat(result.virtual()).isEmpty();
            }
            assertThat(output.getAll()).doesNotContain(pan, HexFormat.of().formatHex(
                    PanProtection.fingerprint(pan.getBytes(StandardCharsets.US_ASCII),
                            verifiedFixtureKey(PAN_HMAC_PRIMARY).orElseThrow())));
        }
        assertThat(resolver.resolve(candidate(21999).getBytes(StandardCharsets.US_ASCII))).isEmpty();
        assertThatThrownBy(() -> resolver.resolve(new byte[16])).isInstanceOfSatisfying(
                ma.cartati.issuer.card.security.PanCardResolver.ResolutionFailure.class,
                e -> assertThat(e.reason().name()).isEqualTo("INVALID_PAN"));
    }

    @Test
    void resolutionAcceptsIncompleteBackfillButRefusesMissingPrimaryAndDivergentMatches() throws SQLException {
        provisionPanPolicy();
        String first = candidate(22001);
        String second = candidate(22002);
        Card firstCard = issueResolutionCard(CardType.CLASSIC, first);
        Card secondCard = issueResolutionCard(CardType.PREPAID, second);
        var resolver = panResolver(PAN_GENERATION, this::verifiedFixtureKey);

        deleteResolutionAlias(firstCard.getId(), PAN_HMAC_SECONDARY);
        try {
            assertThat(resolver.resolve(first.getBytes(StandardCharsets.US_ASCII)).orElseThrow().cardId())
                    .isEqualTo(firstCard.getId());
            deleteResolutionAlias(secondCard.getId(), PAN_HMAC_SECONDARY);
            try {
                insertResolutionAlias(secondCard.getId(), PAN_HMAC_SECONDARY, first);
                assertResolutionFailure(resolver, first, "INCONSISTENT_ALIASES");
                deleteResolutionAlias(firstCard.getId(), PAN_HMAC_PRIMARY);
                try {
                    assertResolutionFailure(resolver, first, "REQUIRED_ALIAS_MISSING");
                } finally {
                    insertResolutionAlias(firstCard.getId(), PAN_HMAC_PRIMARY, first);
                }
            } finally {
                deleteResolutionAlias(secondCard.getId(), PAN_HMAC_SECONDARY);
                insertResolutionAlias(secondCard.getId(), PAN_HMAC_SECONDARY, second);
            }
        } finally {
            insertResolutionAlias(firstCard.getId(), PAN_HMAC_SECONDARY, first);
        }
    }

    @Test
    void resolutionFailsClosedOnMissingKeyOrStaleConfigurationAndRestrictsSqlPrivileges() throws SQLException {
        provisionPanPolicy();
        String pan = candidate(23000);
        assertResolutionFailure(panResolver(PAN_GENERATION,
                version -> version.equals(PAN_HMAC_PRIMARY) ? verifiedFixtureKey(version) : Optional.empty()),
                pan, "KEY_UNAVAILABLE");
        assertResolutionFailure(panResolver(UUID.randomUUID(), this::verifiedFixtureKey), pan, "STALE_CONFIGURATION");
        assertResolutionFailure(panResolver(PAN_GENERATION, version -> {
            throw new IllegalStateException("fixture confidential detail");
        }), pan, "KEY_UNAVAILABLE");

        assertPanSqlState(() -> jdbc.queryForList("SELECT * FROM public.card_pan_protections"), "42501");
        assertPanSqlState(() -> jdbc.queryForList("SELECT * FROM public.card_pan_fingerprints"), "42501");
        try (var connection = panAdmin(); var statement = connection.createStatement();
             var access = statement.executeQuery("""
                     SELECT NOT EXISTS (
                         SELECT 1 FROM pg_proc p
                         CROSS JOIN LATERAL aclexplode(p.proacl) acl
                         WHERE p.oid = 'public.find_card_id_by_pan_fingerprint(uuid,bytea)'::regprocedure
                           AND acl.grantee = 0 AND acl.privilege_type = 'EXECUTE'
                     )
                     """)) {
            assertThat(access.next()).isTrue();
            assertThat(access.getBoolean(1)).isTrue();
        }
        assertThat(jdbc.queryForObject("SELECT public.find_card_id_by_pan_fingerprint(?, ?)", UUID.class,
                UUID.randomUUID(), new byte[32])).isNull();
    }

    private ma.cartati.issuer.card.security.PanCardResolver panResolver(UUID generation,
            ma.cartati.issuer.card.security.VerifiedPanHmacKeys keys) {
        return new ma.cartati.issuer.card.security.PanCardResolver(
                jdbc, resolutionCards, keys, ignored -> {}, generation, transactionManager);
    }

    @Test
    void suspendedIssuanceRefusesJavaBeforeGeneratingOrReservingWithoutBlockingResolution(CapturedOutput output)
            throws SQLException {
        provisionPanPolicy();
        String pan = candidate(23117);
        Card existing = issueResolutionCard(CardType.CLASSIC, pan);
        org.mockito.Mockito.clearInvocations(panGenerator);
        long before = panNoncePosition();
        try (var connection = panAdmin(); var gate = connection.prepareStatement("SELECT pan_set_issuance(?, ?)")) {
            gate.setObject(1, PAN_GENERATION);
            gate.setBoolean(2, false);
            gate.execute();
            try {
                assertThatThrownBy(() -> panAttribution.execute(attempt -> attempt.assign(last4 -> {
                    throw new AssertionError("A suspended instance must not build a card");
                }))).hasMessage("Card PAN issuance unavailable").hasNoCause();
                org.mockito.Mockito.verifyNoInteractions(panGenerator);
                assertThat(panNoncePosition()).isEqualTo(before);
                assertThat(panResolver(PAN_GENERATION, this::verifiedFixtureKey)
                        .resolve(pan.getBytes(StandardCharsets.US_ASCII)).orElseThrow().cardId()).isEqualTo(existing.getId());
            } finally {
                gate.setBoolean(2, true);
                gate.execute();
            }
        }
        assertThat(output.getAll()).doesNotContain(pan, HexFormat.of().formatHex(PanProtection.fingerprint(
                pan.getBytes(StandardCharsets.US_ASCII), verifiedFixtureKey(PAN_HMAC_PRIMARY).orElseThrow())));
    }

    private Optional<javax.crypto.SecretKey> verifiedFixtureKey(UUID version) {
        if (!version.equals(PAN_HMAC_PRIMARY) && !version.equals(PAN_HMAC_SECONDARY)) {
            return Optional.empty();
        }
        byte[] bytes = new byte[32];
        bytes[0] = version.equals(PAN_HMAC_PRIMARY) ? (byte) 2 : (byte) 3;
        return Optional.of(new SecretKeySpec(bytes, "HmacSHA256"));
    }

    private Card issueResolutionCard(CardType type, String pan) {
        UUID account = createStatusAccount(false);
        org.mockito.Mockito.when(panGenerator.generateCandidateBytes())
                .thenAnswer(ignored -> pan.getBytes(StandardCharsets.US_ASCII));
        return panAttribution.execute(attempt -> attempt.assign(last4 -> panFixtureCard(account, last4, type)));
    }

    private static void deleteResolutionAlias(UUID card, UUID version) throws SQLException {
        try (var connection = panAdmin(); var statement = connection.prepareStatement("""
                DELETE FROM public.card_pan_fingerprints WHERE card_id = ? AND hmac_key_version = ?
                """)) {
            statement.setObject(1, card);
            statement.setString(2, version.toString());
            statement.executeUpdate();
        }
    }

    private void insertResolutionAlias(UUID card, UUID version, String pan) {
        insertPanFingerprint(card, version.toString(), PanProtection.fingerprint(
                pan.getBytes(StandardCharsets.US_ASCII), verifiedFixtureKey(version).orElseThrow()));
    }

    private static void assertResolutionFailure(ma.cartati.issuer.card.security.PanCardResolver resolver,
            String pan, String reason) {
        byte[] input = pan.getBytes(StandardCharsets.US_ASCII);
        assertThatThrownBy(() -> resolver.resolve(input)).isInstanceOfSatisfying(
                ma.cartati.issuer.card.security.PanCardResolver.ResolutionFailure.class, failure -> {
                    assertThat(failure.reason().name()).isEqualTo(reason);
                    assertThat(failure).hasMessage("PAN resolution failed: " + reason).hasNoCause();
                });
        assertThat(input).containsOnly(0);
    }

    @Test
    void verifiedInstancesShareTwoVersionsAndResolveAcrossIndependentPools(CapturedOutput output) throws Exception {
        provisionPanPolicy();
        var firstPath = java.nio.file.Files.createTempDirectory("pan-instance-one");
        var secondPath = java.nio.file.Files.createTempDirectory("pan-instance-two");
        writePanFixture(firstPath, (byte) 1, (byte) 2, PAN_SIGNER);
        writePanFixture(secondPath, (byte) 1, (byte) 2, PAN_SIGNER);
        UUID firstAccount = createStatusAccount(false);
        UUID secondAccount = createStatusAccount(false);
        String sharedPan = candidate(27001);
        try (var first = panInstance(firstPath, PAN_ENV); var second = panInstance(secondPath, PAN_ENV);
             var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThat(first.getBean(javax.sql.DataSource.class)).isNotSameAs(second.getBean(javax.sql.DataSource.class));
            var barrier = new CyclicBarrier(2);
            var alternate = new AtomicInteger(27002);
            for (var node : List.of(first, second)) {
                var calls = new AtomicInteger();
                when(node.getBean(PanGenerator.class).generateCandidateBytes()).thenAnswer(ignored -> {
                    if (calls.getAndIncrement() == 0) {
                        barrier.await(10, TimeUnit.SECONDS);
                        return sharedPan.getBytes(StandardCharsets.US_ASCII);
                    }
                    return candidate(alternate.getAndIncrement()).getBytes(StandardCharsets.US_ASCII);
                });
            }
            var a = workers.submit(() -> issueOnNode(first, firstAccount));
            var b = workers.submit(() -> issueOnNode(second, secondAccount));
            var firstCard = a.get(20, TimeUnit.SECONDS);
            var secondCard = b.get(20, TimeUnit.SECONDS);
            assertThat(alternate.get()).isEqualTo(27003);
            assertPanRows(firstCard.getId());
            assertPanRows(secondCard.getId());
            var ids = new ArrayList<UUID>();
            var resolver = second.getBean(ma.cartati.issuer.card.security.PanCardResolver.class);
            for (String pan : List.of(sharedPan, candidate(27002))) {
                ids.add(resolver.resolve(pan.getBytes(StandardCharsets.US_ASCII)).orElseThrow().cardId());
            }
            assertThat(ids).containsExactlyInAnyOrder(firstCard.getId(), secondCard.getId());
            assertThat(output.getAll()).doesNotContain(sharedPan, candidate(27002),
                    HexFormat.of().formatHex(PanManifestFixture.control(PAN_ENV, "aes", PAN_AES, (byte) 1)),
                    HexFormat.of().formatHex(PanProtection.fingerprint(sharedPan.getBytes(StandardCharsets.US_ASCII),
                            verifiedFixtureKey(PAN_HMAC_PRIMARY).orElseThrow())));
        }
    }

    @Test
    void divergentFilesAndSignedRebindingFailBeforeNonceOrLookup(CapturedOutput output) throws Exception {
        provisionPanPolicy();
        var path = java.nio.file.Files.createTempDirectory("pan-mutable-node");
        writePanFixture(path, (byte) 1, (byte) 2, PAN_SIGNER);
        UUID account = createStatusAccount(false);
        String pan = candidate(27101);
        try (var node = panInstance(path, PAN_ENV)) {
            when(node.getBean(PanGenerator.class).generateCandidateBytes())
                    .thenAnswer(ignored -> pan.getBytes(StandardCharsets.US_ASCII));
            var card = issueOnNode(node, account);
            var resolver = node.getBean(ma.cartati.issuer.card.security.PanCardResolver.class);
            assertThat(resolver.resolve(pan.getBytes(StandardCharsets.US_ASCII)).orElseThrow().cardId())
                    .isEqualTo(card.getId());
            for (String usage : List.of("hmac", "aes")) {
                UUID id = usage.equals("aes") ? PAN_AES : PAN_HMAC_PRIMARY;
                PanManifestFixture.key(path, usage, id, (byte) 91);
                long before = panNoncePosition();
                long lookups = panLookups(node);
                assertThatThrownBy(() -> issueOnNode(node, account))
                        .hasMessage("Card key verification unavailable").hasNoCause();
                assertResolutionFailure(resolver, pan, "KEY_UNAVAILABLE");
                assertThat(panNoncePosition()).isEqualTo(before);
                assertThat(panLookups(node)).isEqualTo(lookups);
                writePanFixture(path, (byte) 1, (byte) 2, PAN_SIGNER);
            }
            java.nio.file.Files.delete(path.resolve("hmac-" + PAN_HMAC_SECONDARY + ".key"));
            long before = panNoncePosition();
            long lookups = panLookups(node);
            assertThatThrownBy(() -> issueOnNode(node, account))
                    .hasMessage("Card key verification unavailable").hasNoCause();
            assertResolutionFailure(resolver, pan, "KEY_UNAVAILABLE");
            assertThat(panNoncePosition()).isEqualTo(before);
            assertThat(panLookups(node)).isEqualTo(lookups);
        }

        // A newly signed manifest and matching file still cannot replace the registered binding.
        writePanFixture(path, (byte) 1, (byte) 91, PAN_SIGNER);
        try (var restarted = panInstance(path, PAN_ENV)) {
            when(restarted.getBean(PanGenerator.class).generateCandidateBytes())
                    .thenAnswer(ignored -> pan.getBytes(StandardCharsets.US_ASCII));
            long before = panNoncePosition();
            long lookups = panLookups(restarted);
            assertThatThrownBy(() -> issueOnNode(restarted, account))
                    .hasMessage("Card key verification unavailable").hasNoCause();
            assertResolutionFailure(restarted.getBean(ma.cartati.issuer.card.security.PanCardResolver.class),
                    pan, "KEY_UNAVAILABLE");
            assertThat(panNoncePosition()).isEqualTo(before);
            assertThat(panLookups(restarted)).isEqualTo(lookups);
        }
        assertThat(output.getAll()).doesNotContain(pan,
                HexFormat.of().formatHex(PanManifestFixture.control(PAN_ENV, "hmac", PAN_HMAC_PRIMARY, (byte) 91)),
                HexFormat.of().formatHex(PanManifestFixture.material((byte) 91)));
    }

    private long panLookups(org.springframework.context.annotation.AnnotationConfigApplicationContext node) {
        return org.mockito.Mockito.mockingDetails(node.getBean(JdbcTemplate.class)).getInvocations().stream()
                .filter(invocation -> invocation.getArguments().length > 0
                        && invocation.getArgument(0) instanceof String sql
                        && sql.contains("find_card_id_by_pan_fingerprint"))
                .count();
    }

    @Test
    void rejectsUntrustedAlteredDuplicateWrongEnvironmentAndWrongUsageManifests() throws Exception {
        provisionPanPolicy();
        var path = java.nio.file.Files.createTempDirectory("pan-invalid-manifest");
        writePanFixture(path, (byte) 1, (byte) 2, PanManifestFixture.signer());
        assertThatThrownBy(() -> panInstance(path, PAN_ENV)).hasRootCauseMessage("Card key verification unavailable");
        writePanFixture(path, (byte) 1, (byte) 2, PAN_SIGNER);
        assertThatThrownBy(() -> panInstance(path, "another-test")).hasRootCauseMessage("Card key verification unavailable");
        java.nio.file.Files.writeString(path.resolve("manifest.txt"), "\n", java.nio.file.StandardOpenOption.APPEND);
        assertThatThrownBy(() -> panInstance(path, PAN_ENV)).hasRootCauseMessage("Card key verification unavailable");
        String aesEntry = PanManifestFixture.line(PAN_ENV, "aes", PAN_AES, (byte) 1);
        PanManifestFixture.manifest(path, PAN_SIGNER, PAN_ENV, PAN_GENERATION, aesEntry + aesEntry);
        assertThatThrownBy(() -> panInstance(path, PAN_ENV)).hasRootCauseMessage("Card key verification unavailable");

        PanManifestFixture.manifest(path, PAN_SIGNER, PAN_ENV, PAN_GENERATION, aesEntry
                + PanManifestFixture.line(PAN_ENV, "aes", PAN_HMAC_PRIMARY, (byte) 2));
        try (var node = panInstance(path, PAN_ENV)) {
            var resolver = node.getBean(ma.cartati.issuer.card.security.PanCardResolver.class);
            assertResolutionFailure(resolver, candidate(27201), "KEY_UNAVAILABLE");
        }
        java.nio.file.Files.delete(path.resolve("manifest.sig"));
        assertThatThrownBy(() -> panInstance(path, PAN_ENV)).hasRootCauseMessage("Card key verification unavailable");
    }

    @Test
    void panRegistrySeparatesOperatorApplicationAndOwnerPermissions() throws SQLException {
        provisionPanPolicy();
        assertPanSqlState(() -> jdbc.queryForList("SELECT * FROM pan_key_bindings"), "42501");
        assertPanSqlState(() -> jdbc.update("INSERT INTO pan_key_bindings VALUES (?, 'test-local', 'aes', ?)",
                UUID.randomUUID(), new byte[32]), "42501");
        assertPanSqlState(() -> jdbc.update("UPDATE pan_key_bindings SET control_value = control_value"), "42501");
        assertPanSqlState(() -> jdbc.update("DELETE FROM pan_key_bindings"), "42501");
        try (var connection = panAdmin(); var statement = connection.createStatement()) {
            statement.execute("CREATE ROLE pan_test_operator NOLOGIN");
            statement.execute("GRANT USAGE ON SCHEMA public TO pan_test_operator");
            statement.execute("GRANT INSERT ON public.pan_key_bindings TO pan_test_operator");
            statement.execute("SET ROLE pan_test_operator");
            try (var insert = connection.prepareStatement("INSERT INTO pan_key_bindings VALUES (?, 'test-local', 'aes', ?)")) {
                insert.setObject(1, UUID.randomUUID());
                insert.setBytes(2, new byte[32]);
                assertThat(insert.executeUpdate()).isEqualTo(1);
                insert.setObject(1, PAN_AES);
                assertThatThrownBy(insert::executeUpdate).isInstanceOfSatisfying(SQLException.class,
                        failure -> assertThat(failure.getSQLState()).isEqualTo("23505"));
            }
            for (String sql : List.of("SELECT * FROM pan_key_bindings", "DELETE FROM pan_key_bindings",
                    "UPDATE pan_key_bindings SET control_value = control_value", "TRUNCATE pan_key_bindings")) {
                assertThatThrownBy(() -> statement.execute(sql)).isInstanceOfSatisfying(SQLException.class,
                        failure -> assertThat(failure.getSQLState()).isEqualTo("42501"));
            }
            statement.execute("RESET ROLE");
            assertThatThrownBy(() -> statement.execute("UPDATE pan_key_bindings SET control_value = control_value"))
                    .isInstanceOfSatisfying(SQLException.class,
                            failure -> assertThat(failure.getSQLState()).isEqualTo("P0001"));
        }
    }

    private org.springframework.context.annotation.AnnotationConfigApplicationContext panInstance(
            java.nio.file.Path keys, String environment) {
        var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                "pan-test", Map.of("issuer.card.crypto.enabled", "true", "issuer.card.crypto.resolution-enabled", "true",
                        "issuer.card.crypto.key-directory", keys.toAbsolutePath().toString(),
                        "issuer.card.crypto.trust-key", PanManifestFixture.trust(PAN_SIGNER),
                        "issuer.card.crypto.environment", environment,
                        "issuer.card.crypto.generation", PAN_GENERATION.toString(),
                        "spring.datasource.hikari.maximum-pool-size", "4")));
        context.registerBean("panDataSource", com.zaxxer.hikari.HikariDataSource.class, () -> {
            var config = new com.zaxxer.hikari.HikariConfig();
            config.setJdbcUrl(POSTGRES.getJdbcUrl());
            config.setUsername("issuer_core_app");
            config.setPassword(APP_PASSWORD);
            config.setMaximumPoolSize(4);
            return new com.zaxxer.hikari.HikariDataSource(config);
        });
        context.registerBean("panEntityManagerFactory", org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean.class, () -> {
            var factory = new org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(context.getBean(javax.sql.DataSource.class));
            factory.setPackagesToScan("ma.cartati.issuer");
            factory.setJpaVendorAdapter(new org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of(
                    "hibernate.physical_naming_strategy",
                    org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy.class.getName(),
                    "hibernate.hbm2ddl.auto", "validate"));
            return factory;
        });
        context.registerBean(EntityManager.class, () -> org.springframework.orm.jpa.SharedEntityManagerCreator
                .createSharedEntityManager(context.getBean(jakarta.persistence.EntityManagerFactory.class)));
        context.registerBean(PlatformTransactionManager.class, () ->
                new org.springframework.orm.jpa.JpaTransactionManager(context.getBean(jakarta.persistence.EntityManagerFactory.class)));
        context.registerBean(JdbcTemplate.class, () -> org.mockito.Mockito.spy(
                new JdbcTemplate(context.getBean(javax.sql.DataSource.class))));
        context.registerBean(PanGenerator.class, () -> org.mockito.Mockito.mock(PanGenerator.class));
        context.registerBean(CardPanRepository.class, () -> new CardPanRepository(context.getBean(EntityManager.class)));
        context.registerBean(IdempotencyService.class, () -> new IdempotencyService(
                new org.springframework.data.jpa.repository.support.JpaRepositoryFactory(context.getBean(EntityManager.class))
                        .getRepository(ma.cartati.issuer.idempotency.repository.IdempotencyRecordRepository.class),
                context.getBean(PlatformTransactionManager.class)));
        context.registerBean(ma.cartati.issuer.card.repository.CardRepository.class, () ->
                new org.springframework.data.jpa.repository.support.JpaRepositoryFactory(context.getBean(EntityManager.class))
                        .getRepository(ma.cartati.issuer.card.repository.CardRepository.class));
        context.register(PanCryptographyConfiguration.class);
        try {
            context.refresh();
            return context;
        } catch (RuntimeException failure) {
            context.close();
            throw failure;
        }
    }

    private ClassicCard issueOnNode(org.springframework.context.annotation.AnnotationConfigApplicationContext node,
            UUID accountId) {
        var em = node.getBean(EntityManager.class);
        return node.getBean(CardPanAttribution.class).execute(attempt -> attempt.assign(last4 -> new ClassicCard(
                em.find(BankAccount.class, accountId), last4, NOW, java.time.LocalDate.of(2027, 1, 1),
                em.find(CardLimitPolicy.class, UUID.fromString("d8e28306-a1c7-42d0-8ec9-18cadf6adb61")))));
    }

    @Test
    void concurrentCardReplaysDoNotGenerateAnotherCardPanOrNonce(CapturedOutput output) throws Exception {
        provisionPanPolicy();
        UUID account = createStatusAccount(false);
        UUID actor = UUID.randomUUID();
        var request = cardRequest(actor, account, "card-concurrent-replay", "CLASSIC");
        String pan = candidate(24001);
        when(panGenerator.generateCandidateBytes()).thenAnswer(ignored -> pan.getBytes(StandardCharsets.US_ASCII));
        long before = panNoncePosition();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> issueIdempotent(request, account, () -> {
                entered.countDown();
                awaitBankAccountLatch(release);
            }));
            try {
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                var second = executor.submit(() -> issueIdempotent(request, account, () -> {
                    throw new AssertionError("A replay must not execute business side effects");
                }));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                boolean waiting;
                do {
                    waiting = Boolean.TRUE.equals(jdbc.queryForObject("""
                            SELECT EXISTS (SELECT 1 FROM pg_stat_activity
                               WHERE wait_event_type = 'Lock' AND wait_event = 'advisory'
                                 AND query LIKE '%pg_advisory_xact_lock%')
                            """, Boolean.class));
                    if (!waiting) {
                        Thread.sleep(20);
                    }
                } while (!waiting && System.nanoTime() < deadline);
                assertThat(waiting).isTrue();
                release.countDown();
                assertThat(second.get(20, TimeUnit.SECONDS)).isEqualTo(first.get(20, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
        }
        org.mockito.Mockito.verify(panGenerator).generateCandidateBytes();
        assertThat(panNoncePosition() - before).isEqualTo(1L);
        assertThat(accounts.findById(account).orElseThrow().getBookedBalance()).isEqualByComparingTo("1001");
        assertThat(openingSuccessCount(actor)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards WHERE account_id = ?", Integer.class, account))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_records WHERE actor_id = ?",
                Integer.class, actor.toString())).isEqualTo(1);
        assertThatThrownBy(() -> issueIdempotent(
                cardRequest(actor, account, request.key(), "VIRTUAL"), account, () -> {}))
                .isInstanceOf(IdempotencyService.IdempotencyConflictException.class).hasNoCause();
        assertThat(panNoncePosition() - before).isEqualTo(1L);
        assertThat(output.getAll()).doesNotContain(request.key(), pan);
    }

    @Test
    void cardIdempotencyRollsBackEffectsAndAuditOnCollisionAndOnPostAssignmentFailure() throws SQLException {
        provisionPanPolicy();
        UUID seedAccount = createStatusAccount(false);
        UUID account = createStatusAccount(false);
        UUID actor = UUID.randomUUID();
        String used = candidate(24101);
        String fresh = candidate(24102);
        when(panGenerator.generateCandidateBytes()).thenAnswer(ignored -> used.getBytes(StandardCharsets.US_ASCII));
        panAttribution.execute(attempt -> attempt.assign(last4 -> panFixtureCard(seedAccount, last4, CardType.CLASSIC)));

        var request = cardRequest(actor, account, "card-collision-atomic", "CLASSIC");
        when(panGenerator.generateCandidateBytes()).thenAnswer(ignored -> used.getBytes(StandardCharsets.US_ASCII))
                .thenAnswer(ignored -> fresh.getBytes(StandardCharsets.US_ASCII));
        long before = panNoncePosition();
        var callbacks = new AtomicInteger();
        var issued = issueIdempotent(request, account, callbacks::incrementAndGet);
        assertThat(callbacks.get()).isEqualTo(2);
        assertThat(panNoncePosition() - before).isEqualTo(2L);
        assertThat(accounts.findById(account).orElseThrow().getBookedBalance()).isEqualByComparingTo("1001");
        assertThat(openingSuccessCount(actor)).isEqualTo(1);
        assertThat(issueIdempotent(request, account, () -> {
            throw new AssertionError("Replay must not run after collision retry has committed");
        })).isEqualTo(issued);
        assertThat(panNoncePosition() - before).isEqualTo(2L);
        assertPanRows(UUID.fromString(issued.snapshot()));

        UUID failedAccount = createStatusAccount(false);
        UUID failedActor = UUID.randomUUID();
        var failed = cardRequest(failedActor, failedAccount, "card-failed-atomic", "CLASSIC");
        when(panGenerator.generateCandidateBytes()).thenAnswer(ignored -> candidate(24103).getBytes(StandardCharsets.US_ASCII));
        var uncommitted = new java.util.concurrent.atomic.AtomicReference<UUID>();
        assertThatThrownBy(() -> asAuditActor(failedActor, "AGENT", () ->
                panAttribution.executeIdempotent(failed, attempt -> {
                    accounts.findById(failedAccount).orElseThrow().credit(BigDecimal.ONE);
                    auditWriter.recordSuccess(AuditAction.ACCOUNT_OPENING, failedAccount, null);
                    uncommitted.set(attempt.assign(last4 ->
                            panFixtureCard(failedAccount, last4, CardType.CLASSIC)).getId());
                    var synchronization = new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void beforeCommit(boolean readOnly) {
                            throw new IllegalStateException("fixture commit rejected");
                        }
                    };
                    org.springframework.transaction.support.TransactionSynchronizationManager
                            .registerSynchronization(synchronization);
                    return new IdempotencyService.Response(201, uncommitted.get().toString());
                }))).hasMessage("fixture commit rejected").hasNoCause();
        assertThat(panNoncePosition() - before).isEqualTo(3L);
        assertThat(openingSuccessCount(failedActor)).isZero();
        assertThat(accounts.findById(failedAccount).orElseThrow().getBookedBalance()).isEqualByComparingTo("1000");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_records WHERE actor_id = ?",
                Integer.class, failedActor.toString())).isZero();
        try (var connection = panAdmin(); var statement = connection.prepareStatement("""
                SELECT (SELECT count(*) FROM cards WHERE id = ?)
                     + (SELECT count(*) FROM card_pan_protections WHERE card_id = ?)
                     + (SELECT count(*) FROM card_pan_fingerprints WHERE card_id = ?)
                """)) {
            for (int index = 1; index <= 3; index++) {
                statement.setObject(index, uncommitted.get());
            }
            try (var result = statement.executeQuery()) {
                assertThat(result.next()).isTrue();
                assertThat(result.getInt(1)).isZero();
            }
        }
    }

    private IdempotencyService.Response issueIdempotent(IdempotencyService.Request request,
            UUID account, Runnable beforeAssignment) {
        var response = new java.util.concurrent.atomic.AtomicReference<IdempotencyService.Response>();
        asAuditActor(UUID.fromString(request.actorId()), "AGENT", () ->
                response.set(panAttribution.executeIdempotent(request, attempt -> {
                    accounts.findById(account).orElseThrow().credit(BigDecimal.ONE);
                    auditWriter.recordSuccess(AuditAction.ACCOUNT_OPENING, account, null);
                    beforeAssignment.run();
                    var card = attempt.assign(last4 -> panFixtureCard(account, last4, CardType.CLASSIC));
                    return new IdempotencyService.Response(201, card.getId().toString());
                })));
        return response.get();
    }

    private static IdempotencyService.Request cardRequest(UUID actor, UUID account, String key, String product) {
        return new IdempotencyService.Request(actor.toString(), "TEST_CARD_ISSUANCE", account.toString(),
                key, product + ":" + account, NOW);
    }

    @Autowired
    private IdempotencyService classicIdempotency;

    @Autowired
    private ma.cartati.issuer.card.security.CardVerificationService cardVerification;

    @Autowired
    private ma.cartati.issuer.card.repository.PrepaidBalanceRepository prepaidBalances;

    @Autowired
    private ma.cartati.issuer.card.repository.CardRepository issuanceCards;

    @Autowired
    private ma.cartati.issuer.card.service.CardOppositionService opposition;

    @Autowired
    private ma.cartati.issuer.card.service.CardClosureService cardClosure;

    @MockitoBean
    private ma.cartati.issuer.card.service.CardPendingOperationCheck cardPending;

    @Test
    void prepaidClosureConstraintRejectsPartialWritesAtCommitAsApplicationRole() throws Exception {
        UUID agent = UUID.randomUUID();
        var card = rechargeCard(agent, IdentificationLevel.ANONYMOUS, 29985);
        UUID source = issuanceCards.findById(card.id()).orElseThrow().getFundingSourceId();
        Runnable closeCard = () -> jdbc.update("UPDATE cards SET status = 'CLOSED', version = version + 1 WHERE id = ?",
                card.id());
        Runnable closeBalance = () -> jdbc.update("UPDATE funding_sources SET status = 'CLOSED' WHERE id = ?", source);
        Runnable insertTrace = () -> jdbc.update("""
                INSERT INTO card_closures (card_id, agent_id, reason, closed_at)
                VALUES (?, ?, 'BANK_INITIATIVE', CURRENT_TIMESTAMP)
                """, card.id(), agent);
        for (List<Runnable> edits : List.of(List.of(closeCard), List.of(closeBalance), List.of(insertTrace),
                List.of(closeCard, closeBalance), List.of(closeCard, insertTrace), List.of(closeBalance, insertTrace))) {
            var statementsFinished = new java.util.concurrent.atomic.AtomicBoolean();
            assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                assertThat(jdbc.queryForObject("SELECT current_user", String.class)).isEqualTo("issuer_core_app");
                edits.forEach(Runnable::run);
                statementsFinished.set(true);
            })).hasRootCauseInstanceOf(org.postgresql.util.PSQLException.class)
                    .satisfies(failure -> {
                        var root = (org.postgresql.util.PSQLException) org.springframework.core.NestedExceptionUtils
                                .getMostSpecificCause(failure);
                        assertThat(root.getSQLState()).isEqualTo("23514");
                        assertThat(root.getServerErrorMessage().getConstraint()).isEqualTo("ck_prepaid_closure_consistency");
                    });
            assertThat(statementsFinished).isTrue();
            assertThat(issuanceCards.findById(card.id()).orElseThrow().getStatus().name()).isEqualTo("ACTIVE");
            assertThat(fundingSources.findById(source).orElseThrow().isActive()).isTrue();
        }
        try (var connection = panAdmin();
             var count = connection.prepareStatement("SELECT count(*) FROM card_closures WHERE card_id = ?")) {
            count.setObject(1, card.id());
            try (var rows = count.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getInt(1)).isZero();
            }
        }
    }

    @Test
    void prepaidClosureSerializesWithRechargeAndOpposition() throws Exception {
        UUID agent = UUID.randomUUID();
        var card = rechargeCard(agent, IdentificationLevel.ANONYMOUS, 29984);
        when(cardPending.checkPendingOperations(card.id())).thenReturn(ma.cartati.issuer.account.service.ClosureCheckResult.CLEAR);
        var start = new CountDownLatch(1);
        var result = new java.util.concurrent.atomic.AtomicReference<ma.cartati.issuer.card.dto.ClosureReceipt>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var closing = executor.submit(() -> {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                asAuditActor(agent, "AGENT", () -> result.set(
                        cardClosure.close(card.id(), "BANK_INITIATIVE", "prepaid-race-closing-key")));
                return true;
            });
            var charging = executor.submit(() -> {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                try {
                    rechargeAs(agent, card.id(), "prepaid-race-recharge", 100, "prepaid-race-charging-key");
                    return true;
                } catch (ma.cartati.issuer.card.recharge.RechargeRejection failure) {
                    assertThat(failure.code().name()).isEqualTo("CARD_NOT_ACTIVE");
                    return false;
                }
            });
            var opposing = executor.submit(() -> {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                try {
                    asAuditActor(agent, "AGENT", () -> opposition.oppose(card.id(),
                            ma.cartati.issuer.card.enums.CardOppositionReason.LOST, "prepaid-race-opposing-key"));
                } catch (ma.cartati.issuer.card.service.CardOppositionException failure) {
                    assertThat(failure.code().name()).isEqualTo("CARD_NOT_ACTIVE");
                }
                return true;
            });
            start.countDown();
            closing.get(20, TimeUnit.SECONDS);
            opposing.get(20, TimeUnit.SECONDS);
            assertThat(result.get().returnedAmount()).isEqualTo(charging.get(20, TimeUnit.SECONDS) ? 100 : 0);
        }
        var source = fundingSources.findById(issuanceCards.findById(card.id()).orElseThrow().getFundingSourceId()).orElseThrow();
        assertThat(source.getStatus().name()).isEqualTo("CLOSED");
        assertThat(source.getBookedBalance()).isZero();
    }

    @Test
    void prepaidClosureReturnsFullBalanceOnceAndSkipsLedgerAtZero() throws Exception {
        UUID agent = UUID.randomUUID();
        var nonzero = rechargeCard(agent, IdentificationLevel.ANONYMOUS, 29981);
        var zero = rechargeCard(agent, IdentificationLevel.ANONYMOUS, 29982);
        var credited = rechargeAs(agent, nonzero.id(), "before-prepaid-closure", 12345, "prepaid-before-close-key");
        when(cardPending.checkPendingOperations(any())).thenReturn(ma.cartati.issuer.account.service.ClosureCheckResult.CLEAR);
        asAuditActor(agent, "AGENT", () -> opposition.oppose(nonzero.id(),
                ma.cartati.issuer.card.enums.CardOppositionReason.LOST, "prepaid-before-closure-block"));
        asAuditActor(agent, "AGENT", () -> {
            var result = cardClosure.close(nonzero.id(), "CUSTOMER_REQUEST", "prepaid-close-positive-key");
            assertThat(result.returnedAmount()).isEqualTo(12345);
            assertThat(result.operationId()).isEqualTo(nonzero.id().toString());
            assertThat(result.card().status().name()).isEqualTo("CLOSED");
            assertThat(cardClosure.close(nonzero.id(), "CUSTOMER_REQUEST", "prepaid-close-positive-key")).isEqualTo(result);
            var empty = cardClosure.close(zero.id(), "BANK_INITIATIVE", "prepaid-close-empty-key");
            assertThat(empty.returnedAmount()).isZero();
            assertThat(empty.operationId()).isNull();
        });
        var funds = fundingSources.findById(credited.fundingSourceId()).orElseThrow();
        assertThat(funds.getBookedBalance()).isZero();
        assertThat(funds.getStatus().name()).isEqualTo("CLOSED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM ledger_entries WHERE funding_source_id = ? AND entry_type = 'CLOSURE'
                    AND direction = 'DEBIT' AND amount = 123.45 AND transaction_id IS NULL AND original_entry_id IS NULL
                """, Integer.class, credited.fundingSourceId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM ledger_entries e JOIN cards c ON c.prepaid_balance_id = e.funding_source_id WHERE c.id = ?
                """, Integer.class, zero.id())).isZero();
    }

    @Test
    void prepaidClosureRefusesReservationsAndBlockedSourceAndRollsBackOnLedgerFailure() throws Exception {
        UUID agent = UUID.randomUUID();
        var card = rechargeCard(agent, IdentificationLevel.ANONYMOUS, 29983);
        var credit = rechargeAs(agent, card.id(), "prepaid-close-init", 1000, "prepaid-close-fund-key");
        UUID sourceId = credit.fundingSourceId();
        when(cardPending.checkPendingOperations(card.id())).thenReturn(ma.cartati.issuer.account.service.ClosureCheckResult.CLEAR);
        var tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> fundingSources.findByIdForUpdate(sourceId).orElseThrow().reserve(BigDecimal.ONE));
        assertCardClosureFailure(() -> cardClosure.close(card.id(), "BANK_INITIATIVE", "prepaid-reserved-close"),
                "PREPAID_BALANCE_HAS_RESERVATIONS");
        tx.executeWithoutResult(status -> fundingSources.findByIdForUpdate(sourceId).orElseThrow().release(BigDecimal.ONE));
        try (var connection = panAdmin(); var statement = connection.createStatement()) {
            for (String table : List.of("ledger_entries", "audit_events", "idempotency_records")) {
                statement.execute("REVOKE INSERT ON " + table + " FROM issuer_core_app");
                try {
                    asAuditActor(agent, "AGENT", () -> assertCardClosureFailure(() ->
                            cardClosure.close(card.id(), "BANK_INITIATIVE", "prepaid-close-rollback-key"), "CARD_CLOSURE_UNAVAILABLE"));
                } finally {
                    statement.execute("GRANT INSERT ON " + table + " TO issuer_core_app");
                }
                assertThat(fundingSources.findById(sourceId).orElseThrow().getBookedBalance()).isEqualByComparingTo("10");
                assertThat(issuanceCards.findById(card.id()).orElseThrow().getStatus().name()).isEqualTo("ACTIVE");
            }
        }
        tx.executeWithoutResult(status -> fundingSources.findByIdForUpdate(sourceId).orElseThrow().block());
        assertCardClosureFailure(() -> cardClosure.close(card.id(), "BANK_INITIATIVE", "prepaid-blocked-close"),
                "PREPAID_BALANCE_NOT_ACTIVE");
        assertThat(fundingSources.findById(sourceId).orElseThrow().getStatus().name()).isEqualTo("BLOCKED");
    }

    @Test
    void cardClosureChecksCardIdAndReplaysWithoutChangingFundingOrOpposition() throws Exception {
        provisionPanPolicy();
        UUID agent = UUID.randomUUID();
        UUID account = classicAccount(UUID.randomUUID(), "ACTIVE");
        var counter = new AtomicInteger(29971);
        when(panGenerator.generateCandidateBytes()).thenAnswer(i ->
                candidate(counter.getAndIncrement()).getBytes(StandardCharsets.US_ASCII));
        var classic = oppositionCard(account, CardType.CLASSIC);
        var virtual = oppositionCard(account, CardType.VIRTUAL);
        var expired = oppositionCard(account, CardType.CLASSIC);
        var other = oppositionCard(account, CardType.CLASSIC);
        var prepaid = oppositionCard(account, CardType.PREPAID);
        try (var connection = panAdmin();
             var update = connection.prepareStatement("UPDATE cards SET status = 'EXPIRED' WHERE id = ?")) {
            update.setObject(1, expired.getId());
            update.executeUpdate();
        }
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(agent, "AGENT")));
        var reason = ma.cartati.issuer.card.enums.CardOppositionReason.LOST;
        asAuditActor(agent, "AGENT", () -> opposition.oppose(classic.getId(), reason, "opposition-before-close"));
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            var source = fundingSources.findByIdForUpdate(account).orElseThrow();
            source.credit(new BigDecimal("50"));
            source.reserve(new BigDecimal("12"));
        });
        asAuditActor(agent, "AGENT", () -> {
            assertCardClosureFailure(() -> cardClosure.close(classic.getId(), "CUSTOMER_REQUEST", "close-card-no-check"),
                    "CARD_CLOSURE_UNAVAILABLE");
            when(cardPending.checkPendingOperations(classic.getId())).thenReturn(ma.cartati.issuer.account.service.ClosureCheckResult.BLOCKED);
            assertCardClosureFailure(() -> cardClosure.close(classic.getId(), "CUSTOMER_REQUEST", "close-card-pending-key"),
                    "CARD_HAS_PENDING_OPERATIONS");
            assertThat(issuanceCards.findById(classic.getId()).orElseThrow().getStatus().name()).isEqualTo("BLOCKED");
            for (var card : List.of(classic, virtual, expired)) {
                when(cardPending.checkPendingOperations(card.getId())).thenReturn(ma.cartati.issuer.account.service.ClosureCheckResult.CLEAR);
                var receipt = cardClosure.close(card.getId(), "CUSTOMER_REQUEST", "close-card-success-key");
                assertThat(receipt.returnedAmount()).isZero();
                assertThat(receipt.card().status().name()).isEqualTo("CLOSED");
                assertThat(cardClosure.close(card.getId(), "CUSTOMER_REQUEST", "close-card-success-key")).isEqualTo(receipt);
                assertThatThrownBy(() -> cardClosure.close(card.getId(), "BANK_INITIATIVE", "close-card-success-key"))
                        .isInstanceOf(IdempotencyService.IdempotencyConflictException.class);
                assertCardClosureFailure(() -> cardClosure.close(card.getId(), "CUSTOMER_REQUEST", "close-card-second-key"),
                        "CARD_ALREADY_CLOSED");
            }
            assertCardClosureFailure(() -> cardClosure.close(prepaid.getId(), "CUSTOMER_REQUEST", "close-prepaid-key"),
                    "CARD_CLOSURE_UNAVAILABLE");
        });
        var funds = fundingSources.findById(account).orElseThrow();
        assertThat(funds.getBookedBalance()).isEqualByComparingTo("50");
        assertThat(funds.getReservedAmount()).isEqualByComparingTo("12");
        assertThat(funds.isActive()).isTrue();
        assertThat(issuanceCards.findById(other.getId()).orElseThrow().getStatus().name()).isEqualTo("ACTIVE");
        assertThat(openingSuccessCount(agent)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE funding_source_id = ?", Integer.class, account))
                .isZero();
        try (var connection = panAdmin();
             var reactivate = connection.prepareStatement("UPDATE cards SET status = 'ACTIVE' WHERE id = ?")) {
            reactivate.setObject(1, classic.getId());
            assertThatThrownBy(reactivate::executeUpdate).isInstanceOf(SQLException.class);
        }
    }

    @Test
    void concurrentCardClosuresAndRollbackUseTheSameRootLock() throws Exception {
        provisionPanPolicy();
        UUID agent = UUID.randomUUID();
        UUID account = classicAccount(UUID.randomUUID(), "ACTIVE");
        when(panGenerator.generateCandidateBytes()).thenAnswer(i -> candidate(29979).getBytes(StandardCharsets.US_ASCII));
        var card = oppositionCard(account, CardType.CLASSIC);
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(agent, "AGENT")));
        when(cardPending.checkPendingOperations(card.getId())).thenReturn(ma.cartati.issuer.account.service.ClosureCheckResult.CLEAR);
        try (var connection = panAdmin(); var statement = connection.createStatement()) {
            for (String table : List.of("audit_events", "idempotency_records")) {
                statement.execute("REVOKE INSERT ON " + table + " FROM issuer_core_app");
                try {
                    asAuditActor(agent, "AGENT", () -> assertCardClosureFailure(
                            () -> cardClosure.close(card.getId(), "BANK_INITIATIVE", "closure-rollback-key"), "CARD_CLOSURE_UNAVAILABLE"));
                } finally {
                    statement.execute("GRANT INSERT ON " + table + " TO issuer_core_app");
                }
                assertThat(issuanceCards.findById(card.getId()).orElseThrow().getStatus().name()).isEqualTo("ACTIVE");
            }
        }
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Runnable close = () -> asAuditActor(agent, "AGENT", () ->
                    cardClosure.close(card.getId(), "BANK_INITIATIVE", "closure-concurrent-key"));
            var one = executor.submit(close);
            var two = executor.submit(close);
            one.get(20, TimeUnit.SECONDS);
            two.get(20, TimeUnit.SECONDS);
        }
        assertThat(openingSuccessCount(agent)).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM card_closures WHERE card_id = ?", card.getId()))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    private static void assertCardClosureFailure(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ma.cartati.issuer.card.service.CardClosureException.class,
                failure -> assertThat(failure.code().name()).isEqualTo(code));
    }

    @Test
    void opposesAllProductsAndKeepsFundsAndHistoricalResponse() throws Exception {
        provisionPanPolicy();
        UUID holder = UUID.randomUUID();
        UUID account = classicAccount(holder, "ACTIVE");
        var counter = new AtomicInteger(29901);
        when(panGenerator.generateCandidateBytes()).thenAnswer(i ->
                candidate(counter.getAndIncrement()).getBytes(StandardCharsets.US_ASCII));
        var classic = oppositionCard(account, CardType.CLASSIC);
        var prepaid = oppositionCard(account, CardType.PREPAID);
        var virtual = oppositionCard(account, CardType.VIRTUAL);
        var other = oppositionCard(account, CardType.CLASSIC);
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            var source = fundingSources.findByIdForUpdate(prepaid.getFundingSourceId()).orElseThrow();
            source.credit(new BigDecimal("50"));
            source.reserve(new BigDecimal("12"));
        });
        var reason = ma.cartati.issuer.card.enums.CardOppositionReason.STOLEN;
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(holder, "CLIENT")));
        asAuditActor(holder, "CLIENT", () -> {
            for (Card card : List.of(classic, prepaid, virtual)) {
                var first = opposition.oppose(card.getId(), reason, "opposition-owner-key");
                assertThat(first.status().name()).isEqualTo("BLOCKED");
                assertThat(first.maskedPan()).isEqualTo(card.getMaskedPan());
                assertThat(opposition.oppose(card.getId(), reason, "opposition-owner-key")).isEqualTo(first);
                assertOppositionFailure(() -> opposition.oppose(card.getId(), reason, "opposition-new-key"), "CARD_ALREADY_BLOCKED");
                assertThatThrownBy(() -> opposition.oppose(card.getId(), ma.cartati.issuer.card.enums.CardOppositionReason.LOST,
                        "opposition-owner-key")).isInstanceOf(IdempotencyService.IdempotencyConflictException.class);
            }
        });
        assertThat(issuanceCards.findById(other.getId()).orElseThrow().getStatus().name()).isEqualTo("ACTIVE");
        var source = fundingSources.findById(prepaid.getFundingSourceId()).orElseThrow();
        assertThat(source.getBookedBalance()).isEqualByComparingTo("50");
        assertThat(source.getReservedAmount()).isEqualByComparingTo("12");
        assertThat(source.isActive()).isTrue();
        assertThat(openingSuccessCount(holder)).isEqualTo(3);
        try (var connection = panAdmin();
             var count = connection.prepareStatement("SELECT count(*) FROM card_oppositions WHERE actor_id = ? AND reason = 'STOLEN'")) {
            count.setObject(1, holder);
            try (var rows = count.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getInt(1)).isEqualTo(3);
            }
        }
        assertThatThrownBy(() -> jdbc.update("UPDATE cards SET status = 'ACTIVE', version = version + 1 WHERE id = ?",
                classic.getId())).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM card_oppositions WHERE card_id = ?", classic.getId()))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        UUID agent = UUID.randomUUID();
        assertRechargeRefusal(() -> rechargeAs(agent, prepaid.getId(), "opposed-recharge", 100,
                "opposed-recharge-key"), "CARD_NOT_ACTIVE");
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(agent, "AGENT")));
        asAuditActor(agent, "AGENT", () -> opposition.oppose(other.getId(), reason, "opposition-agent-key"));
        assertThat(issuanceCards.hasUsableOrReactivableCards(account,
                java.time.LocalDate.now(ZoneOffset.UTC), Instant.now())).isFalse();
    }

    @Test
    void oppositionRejectsIneligibleCardsAndRollsBackWithoutAuditOrIdempotency() throws Exception {
        provisionPanPolicy();
        UUID agent = UUID.randomUUID();
        UUID holder = UUID.randomUUID();
        UUID account = classicAccount(holder, "ACTIVE");
        var counter = new AtomicInteger(29911);
        when(panGenerator.generateCandidateBytes()).thenAnswer(i ->
                candidate(counter.getAndIncrement()).getBytes(StandardCharsets.US_ASCII));
        var active = oppositionCard(account, CardType.CLASSIC);
        var expired = panAttribution.execute(attempt ->
                attempt.assign(last4 -> panFixtureCard(account, last4, CardType.VIRTUAL)));
        var used = oppositionCard(account, CardType.VIRTUAL);
        var closed = oppositionCard(account, CardType.CLASSIC);
        var reason = ma.cartati.issuer.card.enums.CardOppositionReason.CUSTOMER_REQUEST;
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(UUID.randomUUID(), "CLIENT")));
        assertOppositionFailure(() -> opposition.oppose(active.getId(), reason, "opposition-foreign-key"), "CARD_NOT_FOUND");
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(agent, "AGENT")));
        assertOppositionFailure(() -> opposition.oppose(UUID.randomUUID(), reason, "opposition-missing-key"), "CARD_NOT_FOUND");
        try (var connection = panAdmin();
             var update = connection.prepareStatement("UPDATE cards SET status = ? WHERE id = ?");
             var permissions = connection.createStatement()) {
            update.setString(1, "USED");
            update.setObject(2, used.getId());
            update.executeUpdate();
            update.setString(1, "CLOSED");
            update.setObject(2, closed.getId());
            update.executeUpdate();
            assertOppositionFailure(() -> opposition.oppose(expired.getId(), reason, "opposition-expired-key"), "CARD_EXPIRED");
            for (var card : List.of(used, closed)) {
                assertOppositionFailure(() -> opposition.oppose(card.getId(), reason, "opposition-inactive-key"), "CARD_NOT_ACTIVE");
            }
            for (String table : List.of("audit_events", "idempotency_records")) {
                permissions.execute("REVOKE INSERT ON " + table + " FROM issuer_core_app");
                try {
                    asAuditActor(agent, "AGENT", () -> assertOppositionFailure(
                            () -> opposition.oppose(active.getId(), reason, "opposition-rollback-key"), "CARD_OPPOSITION_UNAVAILABLE"));
                } finally {
                    permissions.execute("GRANT INSERT ON " + table + " TO issuer_core_app");
                }
                assertThat(issuanceCards.findById(active.getId()).orElseThrow().getStatus().name()).isEqualTo("ACTIVE");
            }
        }
        assertThat(openingSuccessCount(agent)).isZero();
    }

    private Card oppositionCard(UUID account, CardType type) {
        return panAttribution.execute(attempt -> attempt.assign(last4 -> {
            if (type != CardType.VIRTUAL) {
                return panFixtureCard(account, last4, type);
            }
            var source = accounts.findById(account).orElseThrow();
            var policy = cardPolicies.findByTypeAndIdentificationLevelAndRevision(type, null, 1).orElseThrow();
            Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
            var expiry = now.plusSeconds(3600);
            return new VirtualCard(source, source.getHolderId(), last4, now,
                    java.time.LocalDate.ofInstant(expiry, ZoneOffset.UTC), policy, expiry, BigDecimal.ONE, true, null);
        }));
    }

    @Test
    void concurrentOppositionsAndRechargeSerializeOnPrepaidFundingSource() throws Exception {
        provisionPanPolicy();
        UUID agent = UUID.randomUUID();
        UUID account = classicAccount(UUID.randomUUID(), "ACTIVE");
        when(panGenerator.generateCandidateBytes()).thenAnswer(i -> candidate(29921).getBytes(StandardCharsets.US_ASCII));
        var card = oppositionCard(account, CardType.PREPAID);
        var reason = ma.cartati.issuer.card.enums.CardOppositionReason.SUSPECTED_FRAUD;
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(agent, "AGENT")));
        var start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var jobs = new java.util.ArrayList<java.util.concurrent.Future<String>>();
            for (String key : List.of("opposition-concurrent-one", "opposition-concurrent-two")) {
                jobs.add(executor.submit(() -> {
                    assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                    try {
                        asAuditActor(agent, "AGENT", () -> opposition.oppose(card.getId(), reason, key));
                        return "BLOCKED";
                    } catch (ma.cartati.issuer.card.service.CardOppositionException failure) {
                        return failure.code().name();
                    }
                }));
            }
            var recharge = executor.submit(() -> {
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                try {
                    rechargeAs(agent, card.getId(), "race-opposition-recharge", 100, "race-opposition-recharge-key");
                    return true;
                } catch (ma.cartati.issuer.card.recharge.RechargeRejection failure) {
                    assertThat(failure.code().name()).isEqualTo("CARD_NOT_ACTIVE");
                    return false;
                }
            });
            start.countDown();
            assertThat(List.of(jobs.get(0).get(20, TimeUnit.SECONDS), jobs.get(1).get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("BLOCKED", "CARD_ALREADY_BLOCKED");
            boolean credited = recharge.get(20, TimeUnit.SECONDS);
            assertThat(fundingSources.findById(card.getFundingSourceId()).orElseThrow().getBookedBalance())
                    .isEqualByComparingTo(credited ? "1" : "0");
            assertRechargeEffects(card.getId(), card.getFundingSourceId(), credited ? 1 : 0);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action = 'CARD_OPPOSITION' AND resource_id = ?",
                Integer.class, card.getId())).isEqualTo(1);
    }

    private static void assertOppositionFailure(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ma.cartati.issuer.card.service.CardOppositionException.class,
                failure -> assertThat(failure.code().name()).isEqualTo(code));
    }

    @Autowired
    private ma.cartati.issuer.card.service.CardConsultation cardConsultation;

    @Test
    void cardConsultationListsAllProductsAndStatesAndKeepsPrepaidFundsExact() throws Exception {
        provisionPanPolicy();
        UUID holder = UUID.randomUUID();
        UUID account = classicAccount(holder, "ACTIVE");
        var counter = new AtomicInteger(29801);
        when(panGenerator.generateCandidateBytes()).thenAnswer(i ->
                candidate(counter.getAndIncrement()).getBytes(StandardCharsets.US_ASCII));
        var classic = panAttribution.execute(attempt ->
                attempt.assign(last4 -> panFixtureCard(account, last4, CardType.CLASSIC)));
        var virtual = panAttribution.execute(attempt ->
                attempt.assign(last4 -> panFixtureCard(account, last4, CardType.VIRTUAL)));
        var prepaid = panAttribution.execute(attempt ->
                attempt.assign(last4 -> panFixtureCard(account, last4, CardType.PREPAID)));
        try (var connection = panAdmin(); var statement = connection.prepareStatement("UPDATE cards SET status = ? WHERE id = ?")) {
            statement.setString(1, "BLOCKED");
            statement.setObject(2, classic.getId());
            statement.executeUpdate();
        }
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            var source = fundingSources.findByIdForUpdate(prepaid.getFundingSourceId()).orElseThrow();
            source.credit(new BigDecimal("12.34"));
            source.reserve(new BigDecimal("2.34"));
        });
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(holder, "CLIENT")));
        var mine = cardConsultation.myCards();
        assertThat(mine).extracting(ma.cartati.issuer.card.dto.IssuedCard::id)
                .containsExactlyInAnyOrder(classic.getId(), virtual.getId(), prepaid.getId());
        assertThat(cardConsultation.myCards()).isEqualTo(mine);
        assertThat(cardConsultation.card(classic.getId()).status().name()).isEqualTo("BLOCKED");
        try (var connection = panAdmin(); var statement = connection.prepareStatement("UPDATE cards SET status = 'CLOSED' WHERE id = ?")) {
            statement.setObject(1, classic.getId());
            statement.executeUpdate();
        }
        assertThat(cardConsultation.card(classic.getId()).status().name()).isEqualTo("CLOSED");
        var expiredByTime = cardConsultation.card(virtual.getId());
        assertThat(expiredByTime.expiresAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(expiredByTime.status().name()).isEqualTo("ACTIVE");
        try (var connection = panAdmin(); var statement = connection.prepareStatement("UPDATE cards SET status = 'EXPIRED' WHERE id = ?")) {
            statement.setObject(1, virtual.getId());
            statement.executeUpdate();
        }
        assertThat(cardConsultation.card(virtual.getId()).status().name()).isEqualTo("EXPIRED");
        var funds = cardConsultation.prepaidBalance(prepaid.getId());
        assertThat(funds.balance()).isEqualTo(1234);
        assertThat(funds.reservedAmount()).isEqualTo(234);
        assertThat(funds.availableBalance()).isEqualTo(1000);
        assertThat(funds.currency()).isEqualTo("MAD");
        assertThat(openingSuccessCount(holder)).isZero();
        asAuditActor(holder, "CLIENT", () -> {
            assertCardReadFailure(() -> cardConsultation.prepaidBalance(classic.getId()), "CARD_NOT_FOUND");
            assertCardReadFailure(() -> cardConsultation.prepaidBalance(virtual.getId()), "CARD_NOT_FOUND");
        });
        UUID other = UUID.randomUUID();
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(other, "CLIENT")));
        asAuditActor(other, "CLIENT", () -> {
            assertCardReadFailure(() -> cardConsultation.card(prepaid.getId()), "CARD_NOT_FOUND");
            assertCardReadFailure(() -> cardConsultation.card(UUID.randomUUID()), "CARD_NOT_FOUND");
        });
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE actor_id = ? AND action = 'CARD_VIEW' AND outcome = 'REJECTED'
                """, Integer.class, other)).isEqualTo(2);
    }

    @Test
    void agentCardConsultationAuditsEmptyResultsAndFailsClosedOnAuditWriteFailure() throws Exception {
        UUID agent = UUID.randomUUID();
        UUID empty = UUID.randomUUID();
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(agent, "AGENT")));
        when(openingAccess.findTarget(empty)).thenReturn(Optional.of(new AccountOpeningAccess.Target("CLIENT", "BLOCKED")));
        asAuditActor(agent, "AGENT", () -> {
            assertThat(cardConsultation.clientCards(empty)).isEmpty();
            assertThatThrownBy(() -> cardConsultation.clientCards(UUID.randomUUID()))
                    .isInstanceOf(java.util.NoSuchElementException.class);
        });
        assertThat(openingSuccessCount(agent)).isEqualTo(1);
        try (var connection = panAdmin(); var statement = connection.createStatement()) {
            statement.execute("REVOKE INSERT ON audit_events FROM issuer_core_app");
            try {
                asAuditActor(agent, "AGENT", () ->
                        assertCardReadFailure(() -> cardConsultation.clientCards(empty), "CARD_READ_UNAVAILABLE"));
            } finally {
                statement.execute("GRANT INSERT ON audit_events TO issuer_core_app");
            }
        }
        assertThat(openingSuccessCount(agent)).isEqualTo(1);
    }

    private static void assertCardReadFailure(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ma.cartati.issuer.card.service.CardReadException.class,
                failure -> assertThat(failure.code().name()).isEqualTo(code));
    }

    @Test
    void virtualIssuanceIsHistoricalMaskedAndLeavesFundsUntouched(CapturedOutput output) throws Exception {
        provisionPanPolicy();
        UUID client = verifiedOpeningClient(UUID.randomUUID());
        UUID account = fundedVirtualAccount(client);
        var expiry = NOW.plusSeconds(86400);
        var service = classicIssuance();
        when(panGenerator.generateCandidateBytes())
                .thenAnswer(i -> candidate(29601).getBytes(StandardCharsets.US_ASCII))
                .thenAnswer(i -> candidate(29602).getBytes(StandardCharsets.US_ASCII));
        long nonces = panNoncePosition();
        asAuditActor(client, "CLIENT", () -> {
            var first = service.issueVirtual(account, 500000, true, expiry, "merchant-fixture", "virtual-single-use-key");
            assertThat(first.expiresAt()).isEqualTo(expiry);
            assertThat(first.expirationDate()).isEqualTo(java.time.LocalDate.ofInstant(expiry, ZoneOffset.UTC));
            assertThat(first.allowedMerchantId()).isEqualTo("merchant-fixture");
            assertThat(first.singleUse()).isTrue();
            assertThat(first.maxAmount()).isEqualTo(500000);
            assertThat(first.holderId()).isEqualTo(client);
            assertThat(service.issueVirtual(account, 500000, true, expiry, "merchant-fixture", "virtual-single-use-key"))
                    .isEqualTo(first);
            assertThatThrownBy(() -> service.issueVirtual(account, 500000, false, expiry, null, "virtual-single-use-key"))
                    .isInstanceOf(IdempotencyService.IdempotencyConflictException.class);
            assertThat(jdbc.queryForObject("SELECT key_id FROM card_cvv_versions WHERE card_id = ?", UUID.class, first.id()))
                    .isEqualTo(CVV_VERSION);
            var second = service.issueVirtual(account, 100, false, expiry, null, "virtual-multi-use-key");
            assertThat(second.singleUse()).isFalse();
            assertThat(second.allowedMerchantId()).isNull();
        });
        var balance = fundingSources.findById(account).orElseThrow();
        assertThat(balance.getBookedBalance()).isEqualByComparingTo("6000");
        assertThat(balance.getReservedAmount()).isEqualByComparingTo("1000");
        assertThat(panNoncePosition()).isEqualTo(nonces + 2);
        assertThat(openingSuccessCount(client)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE funding_source_id = ?",
                Integer.class, account)).isZero();
        assertThat(jdbc.queryForList("SELECT response_snapshot FROM idempotency_records WHERE actor_id = ?",
                String.class, client.toString())).hasSize(2).allSatisfy(snapshot ->
                        assertThat(snapshot).contains("maskedPan", "expiresAt")
                                .doesNotContain("cvv", candidate(29601), candidate(29602)));
        assertThat(output.getAll()).doesNotContain(candidate(29601), candidate(29602));
        assertThat(issuanceCards.hasUsableOrReactivableCards(account, java.time.LocalDate.ofInstant(NOW, ZoneOffset.UTC), NOW))
                .isTrue();
        assertThat(issuanceCards.hasUsableOrReactivableCards(account,
                java.time.LocalDate.ofInstant(expiry, ZoneOffset.UTC), expiry)).isFalse();
    }

    @Test
    void virtualEligibilityAndBoundsAreCheckedBeforePan() throws Exception {
        provisionPanPolicy();
        UUID client = verifiedOpeningClient(UUID.randomUUID());
        UUID account = fundedVirtualAccount(client);
        var service = classicIssuance();
        var expiry = NOW.plusSeconds(60);
        String key = "virtual-refusal-key";
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(client, "CLIENT", "BLOCKED")));
        assertClassicRefusal(() -> service.issueVirtual(account, 100, false, expiry, null, key), "CLIENT_NOT_ACTIVE");
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(client, "CLIENT", "ACTIVE")));
        assertClassicRefusal(() -> service.issueVirtual(account, 500001, false, expiry, null, key), "INVALID_VIRTUAL_REQUEST");
        assertClassicRefusal(() -> service.issueVirtual(account, 100, false, NOW, null, key), "INVALID_VIRTUAL_REQUEST");
        assertClassicRefusal(() -> service.issueVirtual(account, 100, false, NOW.plusSeconds(86401), null, key), "INVALID_VIRTUAL_REQUEST");
        assertClassicRefusal(() -> service.issueVirtual(classicAccount(UUID.randomUUID(), "ACTIVE"), 100, false, expiry, null, key),
                "ACCOUNT_NOT_FOUND");
        assertClassicRefusal(() -> service.issueVirtual(classicAccount(client, "BLOCKED"), 100, false, expiry, null, key),
                "ACCOUNT_NOT_ACTIVE");
        assertClassicRefusal(() -> service.issueVirtual(classicAccount(client, "CLOSED"), 100, false, expiry, null, key),
                "ACCOUNT_NOT_ACTIVE");
        new TransactionTemplate(transactionManager).executeWithoutResult(tx ->
                fundingSources.findByIdForUpdate(account).orElseThrow().reserve(BigDecimal.ONE));
        assertClassicRefusal(() -> service.issueVirtual(account, 500000, false, expiry, null, key),
                "VIRTUAL_BUDGET_EXCEEDS_AVAILABLE_BALANCE");
        UUID unverified = UUID.randomUUID();
        UUID unverifiedAccount = fundedVirtualAccount(unverified);
        assertClassicRefusal(() -> service.issueVirtual(unverifiedAccount, 100, false, expiry, null, key),
                "IDENTITY_NOT_VERIFIED");
        org.mockito.Mockito.verifyNoInteractions(panGenerator);
    }

    @Test
    void virtualIssuanceWaitsForAccountBlockAndLeavesNoPartialWrites() throws Exception {
        provisionPanPolicy();
        UUID client = verifiedOpeningClient(UUID.randomUUID());
        UUID account = fundedVirtualAccount(client);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var service = classicIssuance();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var blocker = executor.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                fundingSources.findByIdForUpdate(account).orElseThrow().block();
                locked.countDown();
                try {
                    assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(failure);
                }
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            var issuer = executor.submit(() -> assertClassicRefusal(
                    () -> service.issueVirtual(account, 100, false, NOW.plusSeconds(60), null, "virtual-racing-block"),
                    "ACCOUNT_NOT_ACTIVE"));
            try {
                assertThatThrownBy(() -> issuer.get(200, TimeUnit.MILLISECONDS))
                        .isInstanceOf(java.util.concurrent.TimeoutException.class);
            } finally {
                release.countDown();
            }
            blocker.get(10, TimeUnit.SECONDS);
            issuer.get(10, TimeUnit.SECONDS);
        }
        org.mockito.Mockito.verifyNoInteractions(panGenerator);
        assertThat(openingSuccessCount(client)).isZero();
    }

    @Test
    void virtualIssuanceRollsBackOnMissingCvvPolicy() throws Exception {
        provisionPanPolicy();
        UUID client = verifiedOpeningClient(UUID.randomUUID());
        UUID account = fundedVirtualAccount(client);
        var service = classicIssuance();
        when(panGenerator.generateCandidateBytes()).thenAnswer(i -> candidate(29603).getBytes(StandardCharsets.US_ASCII));
        long nonces = panNoncePosition();
        try (var connection = panAdmin(); var statement = connection.createStatement()) {
            statement.execute("DELETE FROM card_cvv_policy");
            try {
                asAuditActor(client, "CLIENT", () -> assertClassicRefusal(() -> service.issueVirtual(account, 100, false,
                        NOW.plusSeconds(60), null, "virtual-rollback-key"), "CARD_ISSUANCE_UNAVAILABLE"));
            } finally {
                provisionPanPolicy();
            }
        }
        assertThat(panNoncePosition()).isEqualTo(nonces + 1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards WHERE account_id = ?", Integer.class, account)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_records WHERE actor_id = ?",
                Integer.class, client.toString())).isZero();
        assertThat(openingSuccessCount(client)).isZero();
    }

    private UUID fundedVirtualAccount(UUID client) {
        UUID account = classicAccount(client, "ACTIVE");
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            var source = fundingSources.findByIdForUpdate(account).orElseThrow();
            source.credit(new BigDecimal("6000.00"));
            source.reserve(new BigDecimal("1000.00"));
        });
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(client, "CLIENT", "ACTIVE")));
        return account;
    }

    @Autowired
    private ma.cartati.issuer.card.recharge.RechargeService recharges;

    @Test
    void prepaidRechargeUsesBookedBalanceAndReplaysAcrossKeys() throws Exception {
        UUID agent = UUID.randomUUID();
        var card = rechargeCard(agent, IdentificationLevel.ANONYMOUS, 29501);
        var verified = rechargeCard(agent, IdentificationLevel.VERIFIED, 29502);
        var first = rechargeAs(agent, card.id(), "first-recharge", 60000, "first-recharge-key");
        new TransactionTemplate(transactionManager).executeWithoutResult(tx ->
                fundingSources.findByIdForUpdate(first.fundingSourceId()).orElseThrow().reserve(new BigDecimal("500.00")));
        var second = rechargeAs(agent, card.id(), "second-recharge", 40000, "second-recharge-key");
        assertThat(rechargeAs(agent, card.id(), "second-recharge", 40000, "second-recharge-key")).isEqualTo(second);
        assertThat(rechargeAs(agent, card.id(), "second-recharge", 40000, "historical-new-key")).isEqualTo(second);
        assertThatThrownBy(() -> rechargeAs(agent, card.id(), "second-recharge", 39999, "different-recharge-key"))
                .isInstanceOf(IdempotencyService.IdempotencyConflictException.class);
        assertThatThrownBy(() -> rechargeAs(agent, card.id(), "different-recharge", 40000, "second-recharge-key"))
                .isInstanceOf(IdempotencyService.IdempotencyConflictException.class);
        assertThatThrownBy(() -> rechargeAs(UUID.randomUUID(), card.id(), "second-recharge", 40000, "other-agent-recharge"))
                .isInstanceOf(IdempotencyService.IdempotencyConflictException.class);
        assertRechargeRefusal(() -> rechargeAs(agent, card.id(), "third-recharge", 1, "third-recharge-key"),
                "PREPAID_PROVISION_LIMIT_EXCEEDED");
        var balance = fundingSources.findById(first.fundingSourceId()).orElseThrow();
        assertThat(balance.getBookedBalance()).isEqualByComparingTo("1000");
        assertThat(balance.getReservedAmount()).isEqualByComparingTo("500");
        assertRechargeEffects(card.id(), first.fundingSourceId(), 2);
        var high = rechargeAs(agent, verified.id(), "verified-recharge", 2000000, "verified-recharge-key");
        assertThat(fundingSources.findById(high.fundingSourceId()).orElseThrow().getBookedBalance())
                .isEqualByComparingTo("20000");
        assertRechargeEffects(verified.id(), high.fundingSourceId(), 1);
    }

    @Test
    void concurrentRechargesCannotExceedPrepaidLimit() throws Exception {
        UUID agent = UUID.randomUUID();
        var card = rechargeCard(agent, IdentificationLevel.ANONYMOUS, 29503);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var jobs = new java.util.ArrayList<java.util.concurrent.Future<String>>();
            for (String suffix : List.of("one", "two")) {
                jobs.add(executor.submit(() -> {
                    try {
                        rechargeAs(agent, card.id(), "operation-" + suffix, 70000, "prepaid-concurrent-" + suffix);
                        return "CREATED";
                    } catch (ma.cartati.issuer.card.recharge.RechargeRejection failure) {
                        return failure.code().name();
                    }
                }));
            }
            assertThat(List.of(jobs.get(0).get(20, TimeUnit.SECONDS), jobs.get(1).get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("CREATED", "PREPAID_PROVISION_LIMIT_EXCEEDED");
        }
        UUID source = jdbc.queryForObject("SELECT prepaid_balance_id FROM cards WHERE id = ?", UUID.class, card.id());
        assertRechargeEffects(card.id(), source, 1);
        assertThat(fundingSources.findById(source).orElseThrow().getBookedBalance()).isEqualByComparingTo("700");
    }

    @Test
    void rechargeRejectsWrongCardTypesDatesStatusesAndInactiveProvision() throws Exception {
        UUID agent = UUID.randomUUID();
        var card = rechargeCard(agent, IdentificationLevel.ANONYMOUS, 29505);
        UUID account = classicAccount(UUID.randomUUID(), "ACTIVE");
        when(panGenerator.generateCandidateBytes())
                .thenAnswer(i -> candidate(29506).getBytes(StandardCharsets.US_ASCII))
                .thenAnswer(i -> candidate(29507).getBytes(StandardCharsets.US_ASCII));
        var classic = panAttribution.execute(attempt ->
                attempt.assign(last4 -> panFixtureCard(account, last4, CardType.CLASSIC))).getId();
        var virtual = panAttribution.execute(attempt ->
                attempt.assign(last4 -> panFixtureCard(account, last4, CardType.VIRTUAL))).getId();
        for (UUID id : List.of(UUID.randomUUID(), classic, virtual)) {
            assertRechargeRefusal(() -> rechargeAs(agent, id, "wrong-card", 100, "wrong-card-recharge-key"),
                    "CARD_NOT_FOUND");
        }
        UUID source = jdbc.queryForObject("SELECT prepaid_balance_id FROM cards WHERE id = ?", UUID.class, card.id());
        try (var connection = panAdmin();
             var statement = connection.prepareStatement("UPDATE cards SET status = ?, expiration_date = ? WHERE id = ?")) {
            statement.setObject(3, card.id());
            for (String status : List.of("BLOCKED", "EXPIRED", "ACTIVE")) {
                statement.setString(1, status);
                statement.setObject(2, status.equals("ACTIVE")
                        ? java.time.LocalDate.now(java.time.ZoneOffset.UTC).minusDays(1) : card.expirationDate());
                statement.executeUpdate();
                String code = status.equals("EXPIRED") || status.equals("ACTIVE") ? "CARD_EXPIRED" : "CARD_NOT_ACTIVE";
                assertRechargeRefusal(() -> rechargeAs(agent, card.id(), "inactive-card", 100, "inactive-card-recharge-key"), code);
            }
            statement.setObject(2, java.time.LocalDate.now(java.time.ZoneOffset.UTC));
            statement.executeUpdate();
        }
        new TransactionTemplate(transactionManager).executeWithoutResult(tx ->
                fundingSources.findByIdForUpdate(source).orElseThrow().block());
        assertRechargeRefusal(() -> rechargeAs(agent, card.id(), "inactive-provision", 100, "inactive-provision-key"),
                "PREPAID_BALANCE_NOT_ACTIVE");
        assertRechargeEffects(card.id(), source, 0);
        var closed = rechargeCard(agent, IdentificationLevel.ANONYMOUS, 29508);
        when(cardPending.checkPendingOperations(closed.id())).thenReturn(ma.cartati.issuer.account.service.ClosureCheckResult.CLEAR);
        asAuditActor(agent, "AGENT", () -> cardClosure.close(closed.id(), "BANK_INITIATIVE", "recharge-test-close-key"));
        assertRechargeRefusal(() -> rechargeAs(agent, closed.id(), "closed-card", 100, "closed-card-recharge"),
                "CARD_NOT_ACTIVE");
    }

    @Test
    void rechargeRollsBackWhenLedgerAuditOrIdempotencyInsertFails() throws Exception {
        UUID agent = UUID.randomUUID();
        var card = rechargeCard(agent, IdentificationLevel.ANONYMOUS, 29504);
        UUID source = jdbc.queryForObject("SELECT prepaid_balance_id FROM cards WHERE id = ?", UUID.class, card.id());
        try (var connection = panAdmin(); var statement = connection.createStatement()) {
            for (String table : List.of("ledger_entries", "audit_events", "idempotency_records")) {
                statement.execute("REVOKE INSERT ON " + table + " FROM issuer_core_app");
                try {
                    assertRechargeRefusal(() -> rechargeAs(agent, card.id(), "recharge-rollback", 1000,
                            "recharge-rollback-key"), "RECHARGE_UNAVAILABLE");
                } finally {
                    statement.execute("GRANT INSERT ON " + table + " TO issuer_core_app");
                }
                assertThat(fundingSources.findById(source).orElseThrow().getBookedBalance()).isZero();
                assertRechargeEffects(card.id(), source, 0);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_records WHERE resource_key = ?",
                        Integer.class, source.toString())).isZero();
            }
        }
    }

    private ma.cartati.issuer.card.dto.IssuedCard rechargeCard(UUID agent, IdentificationLevel level, int candidateId)
            throws SQLException {
        provisionPanPolicy();
        UUID holder = level == IdentificationLevel.VERIFIED ? verifiedOpeningClient(agent) : UUID.randomUUID();
        allowOpening(agent, holder);
        when(panGenerator.generateCandidateBytes()).thenAnswer(i -> candidate(candidateId).getBytes(StandardCharsets.US_ASCII));
        var result = new java.util.concurrent.atomic.AtomicReference<ma.cartati.issuer.card.dto.IssuedCard>();
        asAuditActor(agent, "AGENT", () -> result.set(classicIssuance().issuePrepaid(holder, level, "recharge-issue-" + candidateId)));
        return result.get();
    }

    private ma.cartati.issuer.card.recharge.RechargeService.Result rechargeAs(
            UUID agent, UUID card, String operation, long amount, String key) {
        when(depositActor.currentActor()).thenReturn(Optional.of(new AuthenticatedIdentityContext.Actor(agent, "AGENT")));
        var result = new java.util.concurrent.atomic.AtomicReference<ma.cartati.issuer.card.recharge.RechargeService.Result>();
        asAuditActor(agent, "AGENT", () -> result.set(recharges.recharge(card, operation, amount, "MAD", key)));
        return result.get();
    }

    private static void assertRechargeRefusal(Runnable action, String expected) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ma.cartati.issuer.card.recharge.RechargeRejection.class,
                failure -> assertThat(failure.code().name()).isEqualTo(expected));
    }

    private void assertRechargeEffects(UUID card, UUID source, int expected) {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM prepaid_recharges WHERE prepaid_balance_id = ?",
                Integer.class, source)).isEqualTo(expected);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM ledger_entries WHERE funding_source_id = ? AND entry_type = 'RECHARGE'
                    AND direction = 'CREDIT'
                """, Integer.class, source)).isEqualTo(expected);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE resource_id = ? AND action = 'CARD_RECHARGE'",
                Integer.class, card)).isEqualTo(expected);
    }

    private ma.cartati.issuer.card.service.CardIssuanceService classicIssuance() {
        return new ma.cartati.issuer.card.service.CardIssuanceService(openingAccess, fundingSources, repository,
                cardPolicies, panAttribution, classicIdempotency, auditWriter, cardVerification, prepaidBalances,
                new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC), 5);
    }

    @Test
    void prepaidIssuesBothLevelsWithoutAccountAndReplaysMaskedSnapshot(CapturedOutput output) throws Exception {
        provisionPanPolicy();
        UUID agent = UUID.randomUUID();
        UUID anonymous = UUID.randomUUID();
        UUID verified = verifiedOpeningClient(agent);
        allowOpening(agent, anonymous);
        allowOpening(agent, verified);
        var service = classicIssuance();
        var counter = new AtomicInteger(28701);
        when(panGenerator.generateCandidateBytes()).thenAnswer(i ->
                candidate(counter.getAndIncrement()).getBytes(StandardCharsets.US_ASCII));
        long nonces = panNoncePosition();
        asAuditActor(agent, "AGENT", () -> {
            var first = service.issuePrepaid(anonymous, IdentificationLevel.ANONYMOUS, "prepaid-issue-anonymous");
            assertThat(service.issuePrepaid(anonymous, IdentificationLevel.ANONYMOUS, "prepaid-issue-anonymous"))
                    .isEqualTo(first);
            assertThatThrownBy(() -> service.issuePrepaid(anonymous, IdentificationLevel.VERIFIED, "prepaid-issue-anonymous"))
                    .isInstanceOf(IdempotencyService.IdempotencyConflictException.class);
            var second = service.issuePrepaid(verified, IdentificationLevel.VERIFIED, "prepaid-issue-verified");
            assertPrepaidIssuance(first, IdentificationLevel.ANONYMOUS, 50000, 200000, 100000);
            assertPrepaidIssuance(second, IdentificationLevel.VERIFIED, 200000, 1000000, 2000000);
        });
        assertThat(panNoncePosition()).isEqualTo(nonces + 2);
        assertThat(openingSuccessCount(agent)).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT response_snapshot FROM idempotency_records WHERE actor_id = ?",
                String.class, agent.toString())).hasSize(2).allSatisfy(snapshot ->
                        assertThat(snapshot).contains("maskedPan", "identificationLevel")
                                .doesNotContain("accountId", "cvv", candidate(28701), candidate(28702)));
        assertThat(output.getAll()).doesNotContain(candidate(28701), candidate(28702));
    }

    private void assertPrepaidIssuance(ma.cartati.issuer.card.dto.IssuedCard response,
            IdentificationLevel level, long daily, long monthly, long maximum) {
        assertThat(response.accountId()).isNull();
        assertThat(response.type()).isEqualTo(CardType.PREPAID);
        assertThat(response.status().name()).isEqualTo("ACTIVE");
        assertThat(response.identificationLevel()).isEqualTo(level);
        assertThat(response.currency()).isEqualTo("MAD");
        assertThat(response.expirationDate().toString()).isEqualTo("2031-12-31");
        jdbc.queryForObject("""
                SELECT f.booked_balance, f.reserved_amount, f.status, f.holder_id,
                       p.daily_cents, p.monthly_cents, p.provision_max_cents, v.key_id,
                       (SELECT count(*) FROM ledger_entries WHERE funding_source_id = f.id) AS movements
                FROM cards c JOIN prepaid_balances b ON b.id = c.prepaid_balance_id
                JOIN funding_sources f ON f.id = b.id
                JOIN card_limit_policies p ON p.id = c.policy_id
                JOIN card_cvv_versions v ON v.card_id = c.id
                WHERE c.id = ?
                """, (row, index) -> {
                    assertThat(row.getBigDecimal("booked_balance")).isZero();
                    assertThat(row.getBigDecimal("reserved_amount")).isZero();
                    assertThat(row.getString("status")).isEqualTo("ACTIVE");
                    assertThat(row.getObject("holder_id", UUID.class)).isEqualTo(response.holderId());
                    assertThat(row.getLong("daily_cents")).isEqualTo(daily);
                    assertThat(row.getLong("monthly_cents")).isEqualTo(monthly);
                    assertThat(row.getLong("provision_max_cents")).isEqualTo(maximum);
                    assertThat(row.getObject("key_id", UUID.class)).isEqualTo(CVV_VERSION);
                    assertThat(row.getLong("movements")).isZero();
                    return true;
                }, response.id());
    }

    @Test
    void prepaidRefusesIneligibleTargetsAndInconsistentLevelWithoutEffects() throws Exception {
        provisionPanPolicy();
        UUID agent = UUID.randomUUID();
        UUID client = UUID.randomUUID();
        UUID rejected = UUID.randomUUID();
        allowOpening(agent, client);
        allowOpening(agent, rejected);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            var identity = new IdentityVerification(rejected);
            identity.reject(agent, NOW);
            repository.saveAndFlush(identity);
        });
        var service = classicIssuance();
        String key = "prepaid-eligibility-test";
        assertClassicRefusal(() -> service.issuePrepaid(client, IdentificationLevel.VERIFIED, key), "INVALID_REQUEST");
        assertClassicRefusal(() -> service.issuePrepaid(rejected, IdentificationLevel.ANONYMOUS, key), "IDENTITY_REJECTED");
        when(openingAccess.findTarget(client)).thenReturn(Optional.empty());
        assertClassicRefusal(() -> service.issuePrepaid(client, IdentificationLevel.ANONYMOUS, key), "CLIENT_NOT_FOUND");
        when(openingAccess.findTarget(client)).thenReturn(Optional.of(new AccountOpeningAccess.Target("ADMIN", "ACTIVE")));
        assertClassicRefusal(() -> service.issuePrepaid(client, IdentificationLevel.ANONYMOUS, key), "CLIENT_NOT_FOUND");
        when(openingAccess.findTarget(client)).thenReturn(Optional.of(new AccountOpeningAccess.Target("CLIENT", "BLOCKED")));
        assertClassicRefusal(() -> service.issuePrepaid(client, IdentificationLevel.ANONYMOUS, key), "CLIENT_NOT_ACTIVE");
        org.mockito.Mockito.verifyNoInteractions(panGenerator);
        assertThat(openingSuccessCount(agent)).isZero();
    }

    @Test
    void concurrentPrepaidIntentsCreateOneProvisionAndOneAudit() throws Exception {
        provisionPanPolicy();
        UUID agent = UUID.randomUUID();
        UUID client = UUID.randomUUID();
        allowOpening(agent, client);
        var service = classicIssuance();
        var counter = new AtomicInteger(28710);
        when(panGenerator.generateCandidateBytes()).thenAnswer(i ->
                candidate(counter.getAndIncrement()).getBytes(StandardCharsets.US_ASCII));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var jobs = new java.util.ArrayList<java.util.concurrent.Future<String>>();
            for (String key : List.of("prepaid-concurrent-one", "prepaid-concurrent-two")) {
                jobs.add(executor.submit(() -> {
                    try {
                        asAuditActor(agent, "AGENT", () -> service.issuePrepaid(client, IdentificationLevel.ANONYMOUS, key));
                        return "CREATED";
                    } catch (ma.cartati.issuer.card.service.CardIssuanceException failure) {
                        return failure.reason().name();
                    }
                }));
            }
            assertThat(List.of(jobs.get(0).get(20, TimeUnit.SECONDS), jobs.get(1).get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("CREATED", "PREPAID_CARD_ALREADY_EXISTS");
        }
        assertPrepaidCounts(client, agent, 1);
    }

    @Test
    void prepaidMissingCvvPolicyRollsBackEntireIssuance() throws Exception {
        provisionPanPolicy();
        UUID agent = UUID.randomUUID();
        UUID client = UUID.randomUUID();
        allowOpening(agent, client);
        var service = classicIssuance();
        when(panGenerator.generateCandidateBytes()).thenAnswer(i -> candidate(28720).getBytes(StandardCharsets.US_ASCII));
        long nonces = panNoncePosition();
        try (var connection = panAdmin(); var statement = connection.createStatement()) {
            statement.execute("DELETE FROM card_cvv_policy");
            try {
                asAuditActor(agent, "AGENT", () -> assertClassicRefusal(
                        () -> service.issuePrepaid(client, IdentificationLevel.ANONYMOUS, "prepaid-cvv-failure-test"),
                        "CARD_ISSUANCE_UNAVAILABLE"));
            } finally {
                provisionPanPolicy();
            }
        }
        assertThat(panNoncePosition()).isEqualTo(nonces + 1);
        assertPrepaidCounts(client, agent, 0);
    }

    private void assertPrepaidCounts(UUID holder, UUID agent, int expected) {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards WHERE holder_id = ?", Integer.class, holder))
                .isEqualTo(expected);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM prepaid_balances b JOIN funding_sources f ON f.id = b.id WHERE f.holder_id = ?
                """, Integer.class, holder)).isEqualTo(expected);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_records WHERE actor_id = ?",
                Integer.class, agent.toString())).isEqualTo(expected);
        assertThat(openingSuccessCount(agent)).isEqualTo(expected);
    }

    @Test
    void cvvRotationPreservesEarlierCardsAndWorksAcrossInstances(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path path) throws Exception {
        provisionPanPolicy();
        UUID agent = UUID.randomUUID();
        UUID holder = verifiedOpeningClient(agent);
        allowOpening(agent, holder);
        UUID account = classicAccount(holder, "ACTIVE");
        var issuance = classicIssuance();
        when(panGenerator.generateCandidateBytes())
                .thenAnswer(i -> candidate(27402).getBytes(StandardCharsets.US_ASCII))
                .thenAnswer(i -> candidate(27403).getBytes(StandardCharsets.US_ASCII));
        writePanFixture(path, (byte) 1, (byte) 2, PAN_SIGNER);
        try (var node = panInstance(path, PAN_ENV);
             var connection = panAdmin();
             var update = connection.prepareStatement("UPDATE card_cvv_policy SET key_id = ? WHERE singleton")) {
            var verifier = node.getBean(ma.cartati.issuer.card.security.CardVerificationService.class);
            asAuditActor(agent, "AGENT", () -> {
                var card = issuance.issueClassic(account, "cvv-version-one-key");
                var expiration = java.time.YearMonth.from(card.expirationDate());
                assertThat(verifier.verify(candidate(27402).getBytes(StandardCharsets.US_ASCII), expiration,
                        new byte[] {'2', '9', '7'})).contains(card.id());
                assertThat(verifier.verify(candidate(27402).getBytes(StandardCharsets.US_ASCII), expiration,
                        new byte[] {'2', '9', '8'})).isEmpty();
            });
            update.setObject(1, NEXT_CVV_VERSION);
            update.executeUpdate();
            try {
                asAuditActor(agent, "AGENT", () -> {
                    var card = issuance.issueClassic(account, "cvv-version-two-key");
                    var expiration = java.time.YearMonth.from(card.expirationDate());
                    assertThat(verifier.verify(candidate(27403).getBytes(StandardCharsets.US_ASCII), expiration,
                            new byte[] {'4', '4', '7'})).contains(card.id());
                    var old = issuance.issueClassic(account, "cvv-version-one-key");
                    assertThat(verifier.verify(candidate(27402).getBytes(StandardCharsets.US_ASCII), expiration,
                            new byte[] {'2', '9', '7'})).contains(old.id());
                });
                PanManifestFixture.key(path, "cvv", NEXT_CVV_VERSION, (byte) 6);
                assertThatThrownBy(() -> verifier.verify(candidate(27403).getBytes(StandardCharsets.US_ASCII),
                        java.time.YearMonth.of(2031, 12), new byte[] {'4', '4', '7'}))
                        .isInstanceOf(IllegalStateException.class).hasMessage("Card key verification unavailable");
            } finally {
                update.setObject(1, CVV_VERSION);
                update.executeUpdate();
            }
        }
    }

    @Test
    void cvvPolicyCannotBeChangedByApplicationAndLegacyCardHasNoBinding(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path path) throws Exception {
        provisionPanPolicy();
        UUID account = classicAccount(UUID.randomUUID(), "ACTIVE");
        when(panGenerator.generateCandidateBytes()).thenAnswer(i -> candidate(27401).getBytes(StandardCharsets.US_ASCII));
        var legacy = panAttribution.execute(attempt ->
                attempt.assign(last4 -> panFixtureCard(account, last4, CardType.CLASSIC)));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM card_cvv_versions WHERE card_id = ?",
                Integer.class, legacy.getId())).isZero();
        writePanFixture(path, (byte) 1, (byte) 2, PAN_SIGNER);
        try (var node = panInstance(path, PAN_ENV)) {
            assertThat(node.getBean(ma.cartati.issuer.card.security.CardVerificationService.class)
                    .verify(candidate(27401).getBytes(StandardCharsets.US_ASCII),
                            java.time.YearMonth.from(legacy.getExpirationDate()), new byte[] {'0', '0', '0'}))
                    .isEmpty();
        }
        for (String sql : List.of("UPDATE card_cvv_policy SET key_id = key_id",
                "UPDATE card_cvv_versions SET key_id = key_id", "DELETE FROM card_cvv_versions",
                "INSERT INTO card_cvv_versions SELECT card_id, key_id FROM card_cvv_versions")) {
            assertThatThrownBy(() -> jdbc.execute(sql))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class)
                    .hasRootCauseInstanceOf(SQLException.class);
        }
    }

    @Test
    void classicIssuanceIsMaskedAuditedAtomicAndIdempotent(CapturedOutput output) throws Exception {
        provisionPanPolicy();
        UUID agent = UUID.randomUUID();
        UUID holder = verifiedOpeningClient(agent);
        allowOpening(agent, holder);
        UUID account = classicAccount(holder, "ACTIVE");
        UUID differentAccount = classicAccount(holder, "ACTIVE");
        var service = classicIssuance();
        String firstPan = candidate(24201);
        String secondPan = candidate(24202);
        when(panGenerator.generateCandidateBytes())
                .thenAnswer(i -> firstPan.getBytes(StandardCharsets.US_ASCII))
                .thenAnswer(i -> firstPan.getBytes(StandardCharsets.US_ASCII))
                .thenAnswer(i -> secondPan.getBytes(StandardCharsets.US_ASCII));
        long before = panNoncePosition();
        String key = "classic-http-unit-issue";
        asAuditActor(agent, "AGENT", () -> {
            var first = service.issueClassic(account, key);
            assertThat(first.holderId()).isEqualTo(holder);
            assertThat(first.accountId()).isEqualTo(account);
            assertThat(first.maskedPan()).isEqualTo("************" + firstPan.substring(12));
            assertThat(first.expirationDate()).isEqualTo(java.time.YearMonth.from(NOW.atOffset(java.time.ZoneOffset.UTC))
                    .plusYears(5).atEndOfMonth());
            assertThat(service.issueClassic(account, key)).isEqualTo(first);
            assertThat(jdbc.queryForObject("SELECT key_id FROM card_cvv_versions WHERE card_id = ?",
                    UUID.class, first.id())).isEqualTo(CVV_VERSION);
            assertThatThrownBy(() -> service.issueClassic(differentAccount, key))
                    .isInstanceOf(IdempotencyService.IdempotencyConflictException.class);
            var second = service.issueClassic(account, "classic-next-card-key");
            assertThat(second.id()).isNotEqualTo(first.id());
            assertThat(second.maskedPan()).isEqualTo("************" + secondPan.substring(12));
        });
        assertThat(panNoncePosition() - before).isEqualTo(3L);
        assertThat(accounts.findById(account).orElseThrow().getBookedBalance()).isEqualByComparingTo("0");
        assertThat(accounts.findById(account).orElseThrow().getReservedAmount()).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards WHERE account_id = ?", Integer.class, account))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE actor_id = ? AND action = 'CARD_ISSUANCE'
                    AND resource_type = 'CARD' AND transaction_id IS NULL
                """, Integer.class, agent)).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT response_snapshot FROM idempotency_records WHERE actor_id = ?",
                String.class, agent.toString())).hasSize(2).allSatisfy(snapshot ->
                        assertThat(snapshot).contains("maskedPan").doesNotContain(firstPan, secondPan, "cvv", "ciphertext"));
        assertThat(output.getAll()).doesNotContain(firstPan, secondPan, key);
    }

    @Test
    void classicRefusesIneligibleTargetsAndAccountsBeforeNonce() throws Exception {
        provisionPanPolicy();
        UUID agent = UUID.randomUUID();
        UUID verified = verifiedOpeningClient(agent);
        allowOpening(agent, verified);
        UUID active = classicAccount(verified, "ACTIVE");
        UUID blocked = classicAccount(verified, "BLOCKED");
        UUID closed = classicAccount(verified, "CLOSED");
        UUID unverified = UUID.randomUUID();
        UUID unverifiedAccount = classicAccount(unverified, "ACTIVE");
        when(openingAccess.findTarget(unverified)).thenReturn(Optional.of(new AccountOpeningAccess.Target("CLIENT", "ACTIVE")));
        var service = classicIssuance();
        long before = panNoncePosition();
        String key = "classic-validation-key";
        assertClassicRefusal(() -> service.issueClassic(UUID.randomUUID(), key), "ACCOUNT_NOT_FOUND");
        assertClassicRefusal(() -> service.issueClassic(blocked, key), "ACCOUNT_NOT_ACTIVE");
        assertClassicRefusal(() -> service.issueClassic(closed, key), "ACCOUNT_NOT_ACTIVE");
        assertClassicRefusal(() -> service.issueClassic(unverifiedAccount, key), "IDENTITY_NOT_VERIFIED");
        when(openingAccess.findTarget(verified)).thenReturn(Optional.empty());
        assertClassicRefusal(() -> service.issueClassic(active, key), "CLIENT_NOT_FOUND");
        when(openingAccess.findTarget(verified)).thenReturn(Optional.of(new AccountOpeningAccess.Target("ADMIN", "ACTIVE")));
        assertClassicRefusal(() -> service.issueClassic(active, key), "CLIENT_NOT_FOUND");
        when(openingAccess.findTarget(verified)).thenReturn(Optional.of(new AccountOpeningAccess.Target("CLIENT", "BLOCKED")));
        assertClassicRefusal(() -> service.issueClassic(active, key), "CLIENT_NOT_ACTIVE");
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(verified, "CLIENT")));
        assertThatThrownBy(() -> service.issueClassic(active, key))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        org.mockito.Mockito.verifyNoInteractions(panGenerator);
        assertThat(panNoncePosition()).isEqualTo(before);
    }

    @Test
    void classicAuditFailureRollsBackAndMissingPolicyDoesNotReserveNonce() throws SQLException {
        provisionPanPolicy();
        UUID agent = UUID.randomUUID();
        UUID holder = verifiedOpeningClient(agent);
        allowOpening(agent, holder);
        UUID account = classicAccount(holder, "ACTIVE");
        var service = classicIssuance();
        when(panGenerator.generateCandidateBytes()).thenAnswer(i -> candidate(24301).getBytes(StandardCharsets.US_ASCII));
        long before = panNoncePosition();
        try (var connection = panAdmin(); var statement = connection.createStatement()) {
            statement.execute("REVOKE INSERT ON audit_events FROM issuer_core_app");
            try {
                asAuditActor(agent, "AGENT", () -> assertClassicRefusal(
                        () -> service.issueClassic(account, "classic-audit-failure"), "CARD_ISSUANCE_UNAVAILABLE"));
            } finally {
                statement.execute("GRANT INSERT ON audit_events TO issuer_core_app");
            }
        }
        assertThat(panNoncePosition() - before).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards WHERE account_id = ?", Integer.class, account)).isZero();
        assertThat(openingSuccessCount(agent)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_records WHERE actor_id = ?",
                Integer.class, agent.toString())).isZero();

        var noPolicy = org.mockito.Mockito.mock(CardLimitPolicyRepository.class);
        when(noPolicy.findByTypeAndIdentificationLevelAndRevision(CardType.CLASSIC, null, 1))
                .thenReturn(Optional.empty());
        var withoutPolicy = new ma.cartati.issuer.card.service.CardIssuanceService(
                openingAccess, fundingSources, repository, noPolicy, panAttribution, classicIdempotency,
                auditWriter, cardVerification, prepaidBalances, new com.fasterxml.jackson.databind.ObjectMapper(),
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC), 5);
        assertClassicRefusal(() -> withoutPolicy.issueClassic(account, "classic-policy-failure"), "CARD_ISSUANCE_UNAVAILABLE");
        assertThat(panNoncePosition() - before).isEqualTo(1L);
    }

    private UUID classicAccount(UUID holder, String status) {
        return new TransactionTemplate(transactionManager).execute(tx -> {
            var account = new BankAccount(holder, numbers.nextAccountNumber(), UUID.randomUUID(), NOW);
            if ("BLOCKED".equals(status)) {
                account.block();
            } else if ("CLOSED".equals(status)) {
                account.close(UUID.randomUUID(), NOW);
            }
            return accounts.save(account).getId();
        });
    }

    @Test
    void concurrentClassicIntentsOnOneAccountCanBothSucceed() throws Exception {
        provisionPanPolicy();
        UUID agent = UUID.randomUUID();
        UUID holder = verifiedOpeningClient(agent);
        allowOpening(agent, holder);
        UUID account = classicAccount(holder, "ACTIVE");
        var service = classicIssuance();
        var counter = new AtomicInteger(24401);
        when(panGenerator.generateCandidateBytes()).thenAnswer(i ->
                candidate(counter.getAndIncrement()).getBytes(StandardCharsets.US_ASCII));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> asClassicAgent(service, agent, account, "classic-concurrent-one"));
            var second = executor.submit(() -> asClassicAgent(service, agent, account, "classic-concurrent-two"));
            assertThat(first.get(20, TimeUnit.SECONDS).id()).isNotEqualTo(second.get(20, TimeUnit.SECONDS).id());
        }
        assertThat(counter.get()).isEqualTo(24403);
        assertThat(openingSuccessCount(agent)).isEqualTo(2);
        assertThat(accounts.findById(account).orElseThrow().getBookedBalance()).isEqualByComparingTo("0");
    }

    private ma.cartati.issuer.card.dto.IssuedCard asClassicAgent(
            ma.cartati.issuer.card.service.CardIssuanceService service, UUID actor, UUID account, String key) {
        var result = new java.util.concurrent.atomic.AtomicReference<ma.cartati.issuer.card.dto.IssuedCard>();
        asAuditActor(actor, "AGENT", () -> result.set(service.issueClassic(account, key)));
        return result.get();
    }

    private static void assertClassicRefusal(Runnable action, String reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(
                ma.cartati.issuer.card.service.CardIssuanceException.class,
                failure -> assertThat(failure.reason().name()).isEqualTo(reason));
    }

    private Card panFixtureCard(UUID accountId, String last4, CardType type) {
        var account = accounts.findById(accountId).orElseThrow();
        var expiry = java.time.LocalDate.of(2027, 1, 1);
        var level = type == CardType.PREPAID ? IdentificationLevel.ANONYMOUS : null;
        var policy = cardPolicies.findByTypeAndIdentificationLevelAndRevision(type, level, 1).orElseThrow();
        if (type == CardType.CLASSIC) {
            return new ClassicCard(account, last4, NOW, expiry, policy);
        }
        if (type == CardType.VIRTUAL) {
            return new VirtualCard(account, account.getHolderId(), last4, NOW, expiry, policy,
                    NOW.plusSeconds(60), BigDecimal.ONE, true, null);
        }
        var balance = new PrepaidBalance(account.getHolderId());
        entityManager.persist(balance);
        entityManager.flush();
        return new PrepaidCard(balance, level, last4, NOW, expiry, policy);
    }

    private static String candidate(int suffix) {
        String body = "95040001" + String.format(java.util.Locale.ROOT, "%07d", suffix);
        return body + PanLuhn.checkDigit(body);
    }

    private static byte[] panHmacFixtureKey() {
        byte[] key = new byte[32];
        key[0] = 2;
        return key;
    }

    private static java.sql.Connection panAdmin() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static synchronized void provisionPanPolicy() throws SQLException {
        try (var connection = panAdmin(); var binding = connection.prepareStatement("""
                INSERT INTO public.pan_key_bindings VALUES (?, ?, ?, ?) ON CONFLICT (key_id) DO NOTHING
                """); var statement = connection.prepareStatement("""
                INSERT INTO public.pan_crypto_policy
                    SELECT TRUE, ?, ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM public.pan_crypto_policy)
                """)) {
            registerFixtureBinding(binding, PAN_AES, "aes", (byte) 1);
            registerFixtureBinding(binding, PAN_HMAC_PRIMARY, "hmac", (byte) 2);
            registerFixtureBinding(binding, PAN_HMAC_SECONDARY, "hmac", (byte) 3);
            registerFixtureBinding(binding, CVV_VERSION, "cvv", (byte) 4);
            registerFixtureBinding(binding, NEXT_CVV_VERSION, "cvv", (byte) 5);
            try (var cvv = connection.prepareStatement("""
                    INSERT INTO public.card_cvv_policy VALUES (TRUE, ?) ON CONFLICT (singleton) DO NOTHING
                    """)) {
                cvv.setObject(1, CVV_VERSION);
                cvv.executeUpdate();
            }
            UUID initial = UUID.randomUUID();
            statement.setObject(1, initial);
            statement.setObject(2, PAN_AES);
            statement.setObject(3, PAN_HMAC_PRIMARY);
            statement.setObject(4, null);
            if (statement.executeUpdate() == 1) {
                try (var activation = connection.prepareStatement("SELECT public.pan_transition_hmac(?, ?, ?, ?)");
                     var reopen = connection.prepareStatement("SELECT public.pan_set_issuance(?, TRUE)")) {
                    activation.setObject(1, initial);
                    activation.setObject(2, PAN_GENERATION);
                    activation.setObject(3, PAN_HMAC_PRIMARY);
                    activation.setObject(4, PAN_HMAC_SECONDARY);
                    activation.execute();
                    reopen.setObject(1, PAN_GENERATION);
                    reopen.execute();
                }
            }
        }
    }

    private static void registerFixtureBinding(java.sql.PreparedStatement insert, UUID id, String usage, byte material)
            throws SQLException {
        insert.setObject(1, id);
        insert.setString(2, PAN_ENV);
        insert.setString(3, usage);
        insert.setBytes(4, PanManifestFixture.control(PAN_ENV, usage, id, material));
        insert.executeUpdate();
    }

    private static long panNoncePosition() throws SQLException {
        try (var connection = panAdmin(); var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT CASE WHEN is_called THEN last_value ELSE 0 END FROM pan_nonce_counter")) {
            assertThat(result.next()).isTrue();
            return result.getLong(1);
        }
    }

    private static void assertPanRows(UUID card) throws SQLException {
        try (var connection = panAdmin(); var statement = connection.prepareStatement("""
                SELECT hmac_key_version FROM card_pan_fingerprints WHERE card_id = ?
                """)) {
            statement.setObject(1, card);
            try (var result = statement.executeQuery()) {
                var versions = new ArrayList<String>();
                while (result.next()) {
                    versions.add(result.getString(1));
                }
                assertThat(versions).containsExactlyInAnyOrder(PAN_HMAC_PRIMARY.toString(), PAN_HMAC_SECONDARY.toString());
            }
        }
    }

    @Test
    void validatesVirtualBudgetAndPersistsAnIndependentPrepaidSource() {
        UUID accountId = createStatusAccount(false);
        UUID provisionId = new TransactionTemplate(transactionManager).execute(status -> {
            var account = accounts.findById(accountId).orElseThrow();
            var policy = new CardLimitPolicy(UUID.randomUUID(), CardType.VIRTUAL, null,
                    1, BigDecimal.ONE, new BigDecimal("2.00"), null, new BigDecimal("1.23"));
            var expiry = java.time.LocalDate.of(2027, 1, 1);
            assertThatThrownBy(() -> new VirtualCard(account, account.getHolderId(), "0001", NOW, expiry, policy,
                    NOW.plusSeconds(60), new BigDecimal("1.231"), true, null)).isInstanceOf(IllegalArgumentException.class);
            var virtual = new VirtualCard(account, account.getHolderId(), "0001", NOW, expiry, policy,
                    NOW.plusSeconds(60), new BigDecimal("1.23"), true, "merchant-fixture");
            assertThat(virtual.getMaxAmount()).isEqualByComparingTo("1.23");
            assertThat(virtual.permitsMerchant("other-fixture")).isFalse();
            var provision = new PrepaidBalance(account.getHolderId());
            entityManager.persist(provision);
            return provision.getId();
        });
        assertThat(fundingSources.findById(provisionId)).hasValueSatisfying(source -> {
            assertThat(source).isInstanceOf(PrepaidBalance.class);
            assertThat(source.getBookedBalance()).isZero();
        });
    }

    @Autowired
    private LedgerEntryRepository ledgerEntries;

    @Test
    void projectsOnlyDefinitiveMoneticEntriesForTheUtcWindowWithoutMutations() {
        UUID account = createStatusAccount(false);
        Instant from = Instant.parse("2080-02-01T00:00:00Z");
        Instant to = from.plusSeconds(86400);
        var transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            var source = fundingSources.findByIdForUpdate(account).orElseThrow();
            var capture = ledger.record(source, "read-capture", "Tx-Exact", new BigDecimal("5.01"),
                    LedgerEntryType.CAPTURE, null, from);
            ledger.record(source, "read-refund", "Tx-Exact", new BigDecimal("1.23"),
                    LedgerEntryType.REFUND, capture.getId(), from.plusSeconds(1));
            ledger.record(source, "read-deposit", null, BigDecimal.ONE, LedgerEntryType.DEPOSIT, null, from);
            ledger.record(source, "read-recharge", null, BigDecimal.ONE, LedgerEntryType.RECHARGE, null, from);
            ledger.record(source, "read-late-refund", "Tx-Exact", new BigDecimal("3.78"),
                    LedgerEntryType.REFUND, capture.getId(), to);
        });
        var before = fundingSources.findById(account).orElseThrow().getBookedBalance();
        var service = new ma.cartati.issuer.ledger.service.InternalLedgerReadService(ledgerEntries);
        transaction.setReadOnly(true);
        var rows = transaction.execute(status -> service.read(from, to));
        assertThat(rows).extracting(row -> row.operationId()).containsExactly("read-capture", "read-refund");
        assertThat(rows).extracting(row -> row.transactionId()).containsOnly("Tx-Exact");
        assertThat(rows).extracting(row -> row.amount()).containsExactly(501L, 123L);
        assertThat(rows).allSatisfy(row -> assertThat(row.transactionStatus().name()).isEqualTo("REMBOURSEE"));
        assertThat(fundingSources.findById(account).orElseThrow().getBookedBalance()).isEqualByComparingTo(before);
    }

    @Test
    void accountHistoryPagesCommittedLedgerEntriesAndAuditsEachAgentRead() throws Exception {
        UUID account = createStatusAccount(false);
        UUID empty = createStatusAccount(true);
        UUID agent = allowStatusChanges();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            var source = fundingSources.findByIdForUpdate(account).orElseThrow();
            source.capture(new BigDecimal("100"));
            var capture = ledger.record(source, "history-capture", "Tx-History", new BigDecimal("100"),
                    LedgerEntryType.CAPTURE, null, NOW);
            source.credit(new BigDecimal("1.23"));
            var refund = ledger.record(source, "history-refund", "Tx-History", new BigDecimal("1.23"),
                    LedgerEntryType.REFUND, capture.getId(), NOW);
            // Force the common timestamp and observe UUID order from PostgreSQL itself.
            assertThat(refund.getCreatedAt()).isEqualTo(capture.getCreatedAt());
        });
        var ordered = jdbc.queryForList("""
                SELECT operation_id FROM ledger_entries WHERE funding_source_id = ? ORDER BY created_at DESC, id DESC
                """, String.class, account);
        var mvc = accountMvc();
        asAuditActor(agent, "AGENT", () -> {
            try {
                for (int index = 0; index < 2; index++) {
                    mvc.perform(get("/api/accounts/{id}/operations", account)
                                    .param("page", Integer.toString(index)).param("size", "1"))
                            .andExpect(status().isOk()).andExpect(jsonPath("$.page").value(index))
                            .andExpect(jsonPath("$.size").value(1)).andExpect(jsonPath("$.totalElements").value(2))
                            .andExpect(jsonPath("$.content[0].operationId").value(ordered.get(index)))
                            .andExpect(jsonPath("$.content[0].transactionId").value("Tx-History"))
                            .andExpect(jsonPath("$.content[0].createdAt").value(NOW.toString()))
                            .andExpect(jsonPath("$.content[0].amount").value(ordered.get(index).endsWith("refund") ? 123 : 10000))
                            .andExpect(jsonPath("$.content[0].originalEntryId").doesNotExist());
                }
                mvc.perform(get("/api/accounts/{id}/operations", empty)
                                .param("page", "2147483647").param("size", "100"))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0))
                        .andExpect(jsonPath("$.content").isEmpty());
            } catch (Exception error) {
                throw new AssertionError(error);
            }
        });
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE actor_id = ? AND action = 'ACCOUNT_OPERATIONS_VIEW'
                    AND outcome = 'SUCCESS'
                """, Integer.class, agent)).isEqualTo(3);
    }

    @Autowired
    private DepositService depositService;

    @MockitoBean
    private AuthenticatedIdentityContext depositActor;

    @Test
    void depositsAliasNewKeysWithoutRepeatingEffectsEvenAfterBlocking() {
        UUID account = createStatusAccount(false);
        UUID agent = allowStatusChanges();
        UUID otherAccount = createStatusAccount(false);
        var first = depositAs(agent, account, "deposit-1", 123, "first-deposit-key");
        asAuditActor(agent, "AGENT", () -> block(account, "block-deposit-account"));
        var alias = depositAs(agent, account, "deposit-1", 123, "alias-deposit-key");
        assertThat(alias).isEqualTo(first);
        assertThat(depositAs(agent, account, "deposit-1", 123, "alias-deposit-key")).isEqualTo(first);
        assertThatThrownBy(() -> depositAs(agent, account, "deposit-2", 123, "alias-deposit-key"))
                .isInstanceOf(IdempotencyService.IdempotencyConflictException.class);
        assertThatThrownBy(() -> depositAs(agent, account, "deposit-1", 124, "changed-deposit-key"))
                .isInstanceOf(IdempotencyService.IdempotencyConflictException.class);
        assertThatThrownBy(() -> depositAs(UUID.randomUUID(), account, "deposit-1", 123, "foreign-deposit-key"))
                .isInstanceOf(IdempotencyService.IdempotencyConflictException.class);
        assertThatThrownBy(() -> depositAs(agent, account, "deposit-new", 123, "blocked-deposit-key"))
                .isInstanceOfSatisfying(DepositRejection.class, failure ->
                        assertThat(failure.code()).isEqualTo("ACCOUNT_BLOCKED"));
        depositAs(agent, otherAccount, "deposit-1", 123, "first-deposit-key");
        assertFinancialState(account, FundingSourceStatus.BLOCKED, "1001.23", "100");
        assertDepositEffects(account, 1);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM idempotency_records WHERE resource_key = ? AND operation_type = 'ACCOUNT_DEPOSIT'
                """, Integer.class, account.toString())).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT has_table_privilege(current_user, 'deposits', 'SELECT')
                   AND has_table_privilege(current_user, 'deposits', 'INSERT')
                   AND NOT has_table_privilege(current_user, 'deposits', 'UPDATE')
                   AND NOT has_table_privilege(current_user, 'deposits', 'DELETE')
                   AND NOT has_table_privilege(current_user, 'deposits', 'TRUNCATE')
                """, Boolean.class)).isTrue();
        // Simulate later settlement of the entire balance before closing the account.
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            var source = (BankAccount) fundingSources.findByIdForUpdate(account).orElseThrow();
            source.unblock();
            source.reserve(source.getAvailableBalance());
            source.capture(source.getBookedBalance());
            source.close(agent, NOW);
        });
        assertThat(depositAs(agent, account, "deposit-1", 123, "closed-historical-key")).isEqualTo(first);
        assertFinancialState(account, FundingSourceStatus.CLOSED, "0", "0");
        assertDepositEffects(account, 1);
    }

    @Test
    void rejectsNewDepositsOnClosedOrMissingAccounts() {
        UUID agent = allowStatusChanges();
        UUID id = new TransactionTemplate(transactionManager).execute(status -> {
            var account = new BankAccount(UUID.randomUUID(), numbers.nextAccountNumber(), agent, NOW);
            account.close(agent, NOW);
            return accounts.save(account).getId();
        });
        assertThatThrownBy(() -> depositAs(agent, id, "closed-op", 1, "closed-deposit-key"))
                .isInstanceOfSatisfying(DepositRejection.class, failure -> assertThat(failure.code()).isEqualTo("ACCOUNT_CLOSED"));
        assertThatThrownBy(() -> depositAs(agent, UUID.randomUUID(), "missing-op", 1, "missing-deposit-key"))
                .isInstanceOfSatisfying(DepositRejection.class, failure -> assertThat(failure.code()).isEqualTo("ACCOUNT_NOT_FOUND"));
        assertDepositEffects(id, 0);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void serializesConcurrentDeposits(boolean sameOperation) throws Exception {
        UUID id = createStatusAccount(false);
        UUID agent = allowStatusChanges();
        var start = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> {
                start.await(8, TimeUnit.SECONDS);
                return depositAs(agent, id, "op-1", 100, "concurrent-key-one");
            });
            var second = workers.submit(() -> {
                start.await(8, TimeUnit.SECONDS);
                return depositAs(agent, id, sameOperation ? "op-1" : "op-2", 100, "concurrent-key-two");
            });
            if (sameOperation) {
                assertThat(first.get(15, TimeUnit.SECONDS)).isEqualTo(second.get(15, TimeUnit.SECONDS));
            } else {
                assertThat(first.get(15, TimeUnit.SECONDS)).isNotEqualTo(second.get(15, TimeUnit.SECONDS));
            }
        }
        assertDepositEffects(id, sameOperation ? 1 : 2);
        assertFinancialState(id, FundingSourceStatus.ACTIVE, sameOperation ? "1001" : "1002", "100");
    }

    @Test
    void depositWaitingOnBlockingTransactionSeesTheBlockedAccount() throws Exception {
        UUID id = createStatusAccount(false);
        UUID agent = allowStatusChanges();
        var locked = new CompletableFuture<Integer>();
        var release = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var blocking = workers.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                fundingSources.findByIdForUpdate(id).orElseThrow().block();
                locked.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("Block release timed out");
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
            }));
            try {
                int blocker = locked.get(8, TimeUnit.SECONDS);
                var pending = workers.submit(() -> assertThatThrownBy(
                        () -> depositAs(agent, id, "wait-op", 100, "deposit-wait-for-block"))
                        .isInstanceOfSatisfying(DepositRejection.class,
                                failure -> assertThat(failure.code()).isEqualTo("ACCOUNT_BLOCKED")));
                awaitBlockedStatusQuery(blocker);
                release.countDown();
                blocking.get(12, TimeUnit.SECONDS);
                pending.get(12, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
        }
        assertFinancialState(id, FundingSourceStatus.BLOCKED, "1000", "100");
        assertDepositEffects(id, 0);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ledger_entries", "audit_events", "idempotency_records"})
    void depositRollsBackWhenAnyRequiredWriteFails(String table) throws SQLException {
        UUID id = createStatusAccount(false);
        UUID agent = allowStatusChanges();
        try (var connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("REVOKE INSERT ON " + table + " FROM issuer_core_app");
            try {
                assertThatThrownBy(() -> depositAs(agent, id, "rollback-op", 123, "deposit-rollback-key"))
                        .isInstanceOf(RuntimeException.class);
            } finally {
                statement.execute("GRANT INSERT ON " + table + " TO issuer_core_app");
            }
        }
        assertFinancialState(id, FundingSourceStatus.ACTIVE, "1000", "100");
        assertDepositEffects(id, 0);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_records WHERE resource_key = ?", Integer.class,
                id.toString())).isZero();
    }

    private DepositService.Result depositAs(UUID agent, UUID id, String operationId, long amount, String key) {
        when(depositActor.currentActor()).thenReturn(Optional.of(new AuthenticatedIdentityContext.Actor(agent, "AGENT")));
        var result = new java.util.concurrent.atomic.AtomicReference<DepositService.Result>();
        asAuditActor(agent, "AGENT", () -> result.set(depositService.deposit(id, operationId, amount, "MAD", key)));
        return result.get();
    }

    private void assertDepositEffects(UUID id, int count) {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deposits WHERE bank_account_id = ?", Integer.class, id))
                .isEqualTo(count);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM ledger_entries WHERE funding_source_id = ?
                  AND entry_type = 'DEPOSIT' AND direction = 'CREDIT'
                """, Integer.class, id)).isEqualTo(count);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE resource_id = ? AND action = 'ACCOUNT_DEPOSIT' AND outcome = 'SUCCESS'
                """, Integer.class, id)).isEqualTo(count);
    }

    private static final String LEDGER_TRANSACTION = " Tx-A-ledger-001 ";

    @Test
    void ledgerPersistsExactCentsAndOnlyPermitsSelectAndInsert() {
        UUID source = createStatusAccount(false);
        UUID captured = ledgerCapture(source);
        assertThat(jdbc.queryForObject("SELECT transaction_id FROM ledger_entries WHERE id = ?", String.class, captured))
                .isEqualTo(LEDGER_TRANSACTION);
        assertThat(jdbc.queryForObject("SELECT amount FROM ledger_entries WHERE id = ?", BigDecimal.class, captured))
                .isEqualByComparingTo("100.00");
        assertThatThrownBy(() -> jdbc.update("UPDATE ledger_entries SET amount = 1 WHERE id = ?", captured))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM ledger_entries WHERE id = ?", captured))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> jdbc.execute("TRUNCATE ledger_entries"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO ledger_entries(id, funding_source_id, operation_id, amount, currency, direction,
                    entry_type, created_at) VALUES (?, ?, 'fraction-fixture', 1.001, 'MAD', 'CREDIT', 'DEPOSIT', CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), source)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void ledgerRequiresTheCurrentFundingSourceLock() {
        UUID source = createStatusAccount(false);
        var detached = fundingSources.findById(source).orElseThrow();
        assertThatThrownBy(() -> ledger.record(detached, "fixture", null, BigDecimal.ONE, LedgerEntryType.DEPOSIT, null, NOW))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                ledger.record(fundingSources.findById(source).orElseThrow(), "fixture", null,
                        BigDecimal.ONE, LedgerEntryType.DEPOSIT, null, NOW)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("funding source lock");
    }

    @Test
    void ledgerRejectsDuplicateMovementsButDoesNotMakeOperationIdsGlobal() {
        UUID first = createStatusAccount(false);
        UUID second = createStatusAccount(false);
        ledgerCredit(first, "shared-operation", null, null, "1.23");
        assertThatThrownBy(() -> ledgerCredit(first, "shared-operation", null, null, "1.23"))
                .isInstanceOf(LedgerEntryService.DuplicateLedgerOperationException.class)
                .hasMessage("Ledger operation already recorded").hasNoCause();
        ledgerCredit(second, "shared-operation", null, null, "1.23");
        assertFinancialState(first, FundingSourceStatus.ACTIVE, "1001.23", "100");
        assertFinancialState(second, FundingSourceStatus.ACTIVE, "1001.23", "100");
    }

    @Test
    void ledgerValidatesRefundOriginAndAllowsMultiplePartialRefunds() {
        UUID source = createStatusAccount(false);
        UUID other = createStatusAccount(false);
        UUID capture = ledgerCapture(source);
        assertThatThrownBy(() -> ledgerCredit(other, "wrong-source", LEDGER_TRANSACTION, capture, "1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ledgerCredit(source, "wrong-transaction", "tx-a-ledger-001", capture, "1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ledgerCredit(source, "unknown-capture", LEDGER_TRANSACTION, UUID.randomUUID(), "1"))
                .isInstanceOf(IllegalArgumentException.class);
        ledgerCredit(source, "refund-1", LEDGER_TRANSACTION, capture, "30.25");
        ledgerCredit(source, "refund-2", LEDGER_TRANSACTION, capture, "69.75");
        assertThatThrownBy(() -> ledgerCredit(source, "refund-3", LEDGER_TRANSACTION, capture, "0.01"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("exceeds");
        assertFinancialState(source, FundingSourceStatus.ACTIVE, "1000", "0");
    }

    @Test
    void concurrentLedgerRefundsCannotExceedTheCapture() throws Exception {
        UUID source = createStatusAccount(false);
        UUID capture = ledgerCapture(source);
        var start = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> raceLedgerRefund(start, source, capture, "refund-a"));
            var second = workers.submit(() -> raceLedgerRefund(start, source, capture, "refund-b"));
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        }
        assertFinancialState(source, FundingSourceStatus.ACTIVE, "960", "0");
    }

    @Test
    void rollsBackLedgerBalanceAuditAndIdempotencyTogether() throws SQLException {
        try (var connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE public.ledger_operation_fixture (id UUID PRIMARY KEY)");
            statement.execute("GRANT SELECT, INSERT ON public.ledger_operation_fixture TO issuer_core_app");
        }
        UUID source = createStatusAccount(false);
        UUID agent = UUID.randomUUID();
        var request = new IdempotencyService.Request(agent.toString(), "LEDGER_TEST", source.toString(),
                "ledger-fixture-key", "amount=12.34", NOW);
        asAuditActor(agent, "AGENT", () -> assertThatThrownBy(() -> idempotency.executeReadCommitted(request, () -> {
            var locked = fundingSources.findByIdForUpdate(source).orElseThrow();
            locked.credit(new BigDecimal("12.34"));
            jdbc.update("INSERT INTO ledger_operation_fixture (id) VALUES (?)", source);
            ledger.record(locked, "rollback-fixture", null, new BigDecimal("12.34"), LedgerEntryType.DEPOSIT, null, NOW);
            auditWriter.recordSuccess(AuditAction.ACCOUNT_OPENING, source, null);
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void beforeCommit(boolean readOnly) {
                            throw new IllegalStateException("fixture commit failure");
                        }
                    });
            return new IdempotencyService.Response(200, "fixture");
        })).hasMessage("fixture commit failure"));
        assertFinancialState(source, FundingSourceStatus.ACTIVE, "1000", "100");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE funding_source_id = ?", Integer.class, source))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_operation_fixture WHERE id = ?", Integer.class, source))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE resource_id = ?", Integer.class, source))
                .isZero();
        assertThat(idempotency.replay(request)).isEmpty();
    }

    private UUID ledgerCapture(UUID id) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            var source = fundingSources.findByIdForUpdate(id).orElseThrow();
            source.capture(new BigDecimal("100"));
            return ledger.record(source, "capture-fixture", LEDGER_TRANSACTION, new BigDecimal("100"),
                    LedgerEntryType.CAPTURE, null, NOW).getId();
        });
    }

    private void ledgerCredit(UUID id, String operation, String transaction, UUID capture, String amount) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            var source = fundingSources.findByIdForUpdate(id).orElseThrow();
            BigDecimal value = new BigDecimal(amount);
            source.credit(value);
            ledger.record(source, operation, transaction, value,
                    capture == null ? LedgerEntryType.DEPOSIT : LedgerEntryType.REFUND, capture, NOW);
        });
    }

    private boolean raceLedgerRefund(CyclicBarrier start, UUID source, UUID capture, String operation) throws Exception {
        start.await(8, TimeUnit.SECONDS);
        try {
            ledgerCredit(source, operation, LEDGER_TRANSACTION, capture, "60");
            return true;
        } catch (IllegalStateException failure) {
            assertThat(failure).hasMessageContaining("exceeds captured amount");
            return false;
        }
    }

    @MockitoBean
    private AccountOpeningAccess openingAccess;

    @MockitoBean
    private LinkedCardClosureCheck linkedCards;

    @MockitoBean
    private PendingOperationClosureCheck pendingOperations;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) throws SQLException, java.io.IOException {
        POSTGRES.start();
        try (var connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                var statement = connection.createStatement()) {
            statement.execute("""
                    CREATE ROLE issuer_core_flyway LOGIN PASSWORD '%s';
                    CREATE ROLE issuer_core_app LOGIN PASSWORD '%s';
                    REVOKE ALL ON DATABASE issuer_core FROM PUBLIC;
                    GRANT CONNECT ON DATABASE issuer_core TO issuer_core_flyway, issuer_core_app;
                    REVOKE ALL ON SCHEMA public FROM PUBLIC;
                    ALTER SCHEMA public OWNER TO issuer_core_flyway;
                    GRANT USAGE ON SCHEMA public TO issuer_core_app;
                    """.formatted(FLYWAY_PASSWORD, APP_PASSWORD));
        }
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", () -> "issuer_core_app");
        properties.add("spring.datasource.password", () -> APP_PASSWORD);
        properties.add("spring.datasource.hikari.jdbc-url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.hikari.username", () -> "issuer_core_app");
        properties.add("spring.datasource.hikari.password", () -> APP_PASSWORD);
        properties.add("spring.flyway.enabled", () -> true);
        properties.add("spring.flyway.url", POSTGRES::getJdbcUrl);
        properties.add("spring.flyway.user", () -> "issuer_core_flyway");
        properties.add("spring.flyway.password", () -> FLYWAY_PASSWORD);
        properties.add("spring.flyway.clean-disabled", () -> true);
        properties.add("spring.flyway.locations", () -> "classpath:db/migration,classpath:db/postgresql");
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        properties.add("spring.sql.init.mode", () -> "never");
        var keyDirectory = java.nio.file.Files.createDirectories(java.nio.file.Path.of(
                "target", "pan-fixtures-" + PAN_GENERATION).toAbsolutePath());
        writePanFixture(keyDirectory, (byte) 1, (byte) 2, PAN_SIGNER);
        properties.add("issuer.card.crypto.enabled", () -> true);
        properties.add("issuer.card.crypto.key-directory", keyDirectory::toString);
        properties.add("issuer.card.crypto.generation", PAN_GENERATION::toString);
        properties.add("issuer.card.crypto.trust-key", () -> PanManifestFixture.trust(PAN_SIGNER));
        properties.add("issuer.card.crypto.environment", () -> PAN_ENV);
    }

    private static void writePanFixture(java.nio.file.Path directory, byte aes, byte hmac, java.security.KeyPair signer)
            throws java.io.IOException {
        PanManifestFixture.key(directory, "aes", PAN_AES, aes);
        PanManifestFixture.key(directory, "hmac", PAN_HMAC_PRIMARY, hmac);
        PanManifestFixture.key(directory, "hmac", PAN_HMAC_SECONDARY, (byte) 3);
        PanManifestFixture.key(directory, "cvv", CVV_VERSION, (byte) 4);
        PanManifestFixture.key(directory, "cvv", NEXT_CVV_VERSION, (byte) 5);
        PanManifestFixture.manifest(directory, signer, PAN_ENV, PAN_GENERATION,
                PanManifestFixture.line(PAN_ENV, "aes", PAN_AES, aes)
                        + PanManifestFixture.line(PAN_ENV, "hmac", PAN_HMAC_PRIMARY, hmac)
                        + PanManifestFixture.line(PAN_ENV, "hmac", PAN_HMAC_SECONDARY, (byte) 3)
                        + PanManifestFixture.line(PAN_ENV, "cvv", CVV_VERSION, (byte) 4)
                        + PanManifestFixture.line(PAN_ENV, "cvv", NEXT_CVV_VERSION, (byte) 5));
    }

    @AfterAll
    static void stopPostgres() {
        POSTGRES.stop();
    }

    @Test
    void httpOpeningReturnsTheOriginalAccountAfterStateChangesAndCommitsOneAudit() {
        UUID agent = UUID.randomUUID();
        UUID holder = verifiedOpeningClient(agent);
        allowOpening(agent, holder);
        var mvc = accountMvc();
        asAuditActor(agent, "AGENT", () -> {
            try {
                var initial = openAccountHttp(mvc, holder, "postgres-http-opening").getResponse();
                assertThat(initial.getStatus()).isEqualTo(201);
                UUID id = jdbc.queryForObject("SELECT id FROM funding_sources WHERE holder_id = ?", UUID.class, holder);
                new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                        fundingSources.findByIdForUpdate(id).orElseThrow().credit(BigDecimal.TEN));
                var replay = openAccountHttp(mvc, holder, "postgres-http-opening").getResponse();
                assertThat(replay.getStatus()).isEqualTo(201);
                assertThat(replay.getContentAsString()).isEqualTo(initial.getContentAsString()).contains("\"balance\":0");
                assertThat(openingSuccessCount(agent)).isEqualTo(1);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_records WHERE actor_id = ?",
                        Integer.class, agent.toString())).isEqualTo(1);
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        });
    }

    private MockMvc accountMvc() {
        return org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(new BankAccountController(bankAccounts))
                .setControllerAdvice(new IssuerExceptionHandler()).build();
    }

    @Test
    void httpReadKeepsTheSameNotFoundResponseForMissingAndUnownedAccounts() {
        UUID client = UUID.randomUUID();
        UUID unowned = createFundedAccount(new TransactionTemplate(transactionManager));
        UUID missing = UUID.randomUUID();
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(client, "CLIENT")));
        var mvc = accountMvc();
        asAuditActor(client, "CLIENT", () -> {
            try {
                var json = new com.fasterxml.jackson.databind.ObjectMapper();
                for (UUID id : List.of(unowned, missing)) {
                    var response = mvc.perform(get("/api/accounts/{id}/balance", id)).andReturn().getResponse();
                    assertThat(response.getStatus()).isEqualTo(404);
                    var body = json.readTree(response.getContentAsString());
                    assertThat(body.path("code").asText()).isEqualTo("ACCOUNT_NOT_FOUND");
                    assertThat(body.path("message").asText()).isEqualTo("Compte introuvable");
                    assertThat(response.getContentAsString()).doesNotContain(id.toString());
                }
                assertThat(auditCount(client)).isEqualTo(2);
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        });
    }

    private static MvcResult openAccountHttp(MockMvc mvc, UUID holder, String key) throws Exception {
        return mvc.perform(post("/api/accounts").header("Idempotency-Key", key)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"clientId\":\"" + holder + "\",\"currency\":\"MAD\"}")).andReturn();
    }

    @Test
    void closesAndReplaysWithImmutableMetadataAndAnAuditedReason() {
        UUID id = closureAccount(false, "0", "0");
        UUID agent = allowClosure();
        var before = accounts.findById(id).orElseThrow();
        asAuditActor(agent, "AGENT", () -> {
            var closed = closeAccount(id, "closure-history-key");
            assertThat(closeAccount(id, "closure-history-key")).isEqualTo(closed);
            assertThat(closed.closedBy()).isEqualTo(agent);
            assertThat(closed.account().accountNumber()).isEqualTo(before.getAccountNumber());
            assertThat(closed.account().clientId()).isEqualTo(before.getHolderId());
            assertThat(closed.account().status()).isEqualTo(FundingSourceStatus.CLOSED);
            assertThat(accounts.findById(id).orElseThrow().getClosedAt()).isEqualTo(closed.closedAt());
            assertThatThrownBy(() -> bankAccounts.closeAccount(id, AccountClosureReason.BANK_INITIATIVE,
                    "closure-history-key")).isInstanceOf(IdempotencyConflictException.class);
            assertClosureRefusal(() -> closeAccount(id, "closure-fresh-key-1"), AccountStatusException.Code.ACCOUNT_CLOSED);
            assertClosureRefusal(() -> unblock(id, "closure-unblock-key"), AccountStatusException.Code.ACCOUNT_CLOSED);
        });
        assertThat(closureSuccessCount(agent)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT business_reason_code FROM audit_events WHERE actor_id = ?
                  AND action = 'ACCOUNT_CLOSURE' AND outcome = 'SUCCESS'
                """, String.class, agent)).isEqualTo("CUSTOMER_REQUEST");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM bank_accounts WHERE id = ?", id)).rootCause()
                .isInstanceOfSatisfying(PSQLException.class, failure -> assertThat(failure.getSQLState()).isEqualTo("42501"));
        assertFinancialState(id, FundingSourceStatus.CLOSED, "0", "0");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void concurrentClosuresCommitOnce(boolean sameKey) throws Exception {
        UUID id = closureAccount(false, "0", "0");
        UUID agent = allowClosure();
        var pending = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> raceClosure(agent, id, "closure-concurrent-key", pending));
            var second = workers.submit(() -> raceClosure(agent, id,
                    sameKey ? "closure-concurrent-key" : "closure-distinct-key", pending));
            var results = List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
            assertThat(results.stream().filter(ClosedAccount.class::isInstance).count()).isEqualTo(sameKey ? 2L : 1L);
            if (sameKey) {
                assertThat(results.getFirst()).isEqualTo(results.getLast());
            } else {
                assertThat(results).contains(AccountStatusException.Code.ACCOUNT_CLOSED);
            }
        }
        assertThat(closureSuccessCount(agent)).isEqualTo(1);
        assertFinancialState(id, FundingSourceStatus.CLOSED, "0", "0");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "block,false,0,0,ACCOUNT_BLOCKED,BLOCKED,0,0",
        "unblock,true,0,0,SUCCESS,CLOSED,0,0",
        "credit,false,0,0,ACCOUNT_BALANCE_NOT_ZERO,ACTIVE,1,0",
        "reserve,false,100,0,ACCOUNT_HAS_RESERVATIONS,ACTIVE,100,1",
        "capture,false,100,100,SUCCESS,CLOSED,0,0",
        "release,false,100,100,ACCOUNT_BALANCE_NOT_ZERO,ACTIVE,100,0"
    })
    void closureWaitsForRootLockAndUsesStateCommittedByOtherOperations(
            String operation, boolean initiallyBlocked, String booked, String reserved, String expected,
            FundingSourceStatus finalStatus, String finalBooked, String finalReserved) throws Exception {
        UUID id = closureAccount(initiallyBlocked, booked, reserved);
        UUID agent = allowClosure();
        var transaction = new TransactionTemplate(transactionManager);
        var locked = new CompletableFuture<Integer>();
        var finish = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> transaction.executeWithoutResult(status -> {
                var source = fundingSources.findByIdForUpdate(id).orElseThrow();
                locked.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                awaitBankAccountLatch(finish);
                switch (operation) {
                    case "block" -> source.block();
                    case "unblock" -> source.unblock();
                    case "credit" -> source.credit(BigDecimal.ONE);
                    case "reserve" -> source.reserve(BigDecimal.ONE);
                    case "capture" -> source.capture(new BigDecimal("100"));
                    case "release" -> source.release(new BigDecimal("100"));
                    default -> throw new AssertionError(operation);
                }
            }));
            try {
                int blocker = locked.get(8, TimeUnit.SECONDS);
                var second = workers.submit(() -> raceClosure(agent, id, "closure-wait-root", new CyclicBarrier(1)));
                awaitBlockedStatusQuery(blocker);
                finish.countDown();
                first.get(10, TimeUnit.SECONDS);
                Object outcome = second.get(10, TimeUnit.SECONDS);
                if ("SUCCESS".equals(expected)) {
                    assertThat(outcome).isInstanceOf(ClosedAccount.class);
                } else {
                    assertThat(outcome).isEqualTo(AccountStatusException.Code.valueOf(expected));
                }
            } finally {
                finish.countDown();
            }
        }
        assertFinancialState(id, finalStatus, finalBooked, finalReserved);
        assertThat(closureSuccessCount(agent)).isEqualTo("SUCCESS".equals(expected) ? 1 : 0);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"audit_events", "idempotency_records"})
    void closureRollsBackStatusMetadataAndAuditWhenAnAtomicInsertFails(String table) throws SQLException {
        UUID id = closureAccount(false, "0", "0");
        UUID agent = allowClosure();
        try (var connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("REVOKE INSERT ON " + table + " FROM issuer_core_app");
            try {
                asAuditActor(agent, "AGENT", () -> assertClosureRefusal(() -> closeAccount(id, "closure-rollback-key"),
                        AccountStatusException.Code.ACCOUNT_OPERATION_UNAVAILABLE));
            } finally {
                statement.execute("GRANT INSERT ON " + table + " TO issuer_core_app");
            }
        }
        var account = accounts.findById(id).orElseThrow();
        assertThat(account.isActive()).isTrue();
        assertThat(account.getClosedAt()).isNull();
        assertThat(account.getClosedBy()).isNull();
        assertThat(closureSuccessCount(agent)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_records WHERE actor_id = ?", Integer.class,
                agent.toString())).isZero();
    }

    private UUID allowClosure() {
        UUID agent = allowStatusChanges();
        when(pendingOperations.checkPendingOperations(any())).thenReturn(ClosureCheckResult.CLEAR);
        when(linkedCards.checkLinkedCards(any())).thenReturn(ClosureCheckResult.CLEAR);
        return agent;
    }

    private UUID closureAccount(boolean blocked, String booked, String reserved) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            var account = new BankAccount(UUID.randomUUID(), numbers.nextAccountNumber(), UUID.randomUUID(), NOW);
            if (!"0".equals(booked)) {
                account.credit(new BigDecimal(booked));
            }
            if (!"0".equals(reserved)) {
                account.reserve(new BigDecimal(reserved));
            }
            if (blocked) {
                account.block();
            }
            return accounts.save(account).getId();
        });
    }

    private ClosedAccount closeAccount(UUID id, String key) {
        return bankAccounts.closeAccount(id, AccountClosureReason.CUSTOMER_REQUEST, key);
    }

    private Object raceClosure(UUID agent, UUID id, String key, CyclicBarrier barrier) {
        var result = new java.util.concurrent.atomic.AtomicReference<>();
        asAuditActor(agent, "AGENT", () -> {
            await(barrier);
            try {
                result.set(closeAccount(id, key));
            } catch (AccountStatusException failure) {
                result.set(failure.code());
            }
        });
        return result.get();
    }

    private static void assertClosureRefusal(Runnable call, AccountStatusException.Code expected) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(AccountStatusException.class,
                failure -> assertThat(failure.code()).isEqualTo(expected));
    }

    private int closureSuccessCount(UUID agent) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE actor_id = ?
                AND action = 'ACCOUNT_CLOSURE' AND outcome = 'SUCCESS'
                """, Integer.class, agent);
    }

    @Test
    void v13PreservesHistoricalReasonsAndMaintainsAuditPermissions() throws SQLException {
        String schema = "audit_v13_" + UUID.randomUUID().toString().replace("-", "");
        var migrations = org.flywaydb.core.Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .schemas(schema).defaultSchema(schema)
                .locations("classpath:db/migration", "classpath:db/postgresql");
        migrations.target("12").load().migrate();
        String table = schema + ".audit_events";
        UUID historicalClosure = UUID.randomUUID();
        UUID historicalBlock = UUID.randomUUID();
        try (var connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var insert = connection.prepareStatement("""
                     INSERT INTO %s (id, actor_id, actor_role, action, resource_type, resource_id,
                                     occurred_at, outcome, business_reason_code)
                     VALUES (?, ?, 'AGENT', ?, 'BANK_ACCOUNT', ?, CURRENT_TIMESTAMP, 'SUCCESS', ?)
                     """.formatted(table))) {
            UUID actor = UUID.randomUUID();
            UUID resource = UUID.randomUUID();
            insert.setObject(1, historicalClosure);
            insert.setObject(2, actor);
            insert.setString(3, "ACCOUNT_CLOSURE");
            insert.setObject(4, resource);
            insert.setString(5, null);
            assertThat(insert.executeUpdate()).isEqualTo(1);
            insert.setObject(1, historicalBlock);
            insert.setString(3, "ACCOUNT_BLOCKING");
            insert.setString(5, "OPERATIONAL_REVIEW");
            assertThat(insert.executeUpdate()).isEqualTo(1);

            assertThat(migrations.target("13").load().migrate().migrationsExecuted).isEqualTo(1);
            try (var check = connection.prepareStatement("SELECT business_reason_code FROM " + table + " WHERE id = ?")) {
                check.setObject(1, historicalClosure);
                try (var result = check.executeQuery()) {
                    assertThat(result.next()).isTrue();
                    assertThat(result.getString(1)).isNull();
                }
                check.setObject(1, historicalBlock);
                try (var result = check.executeQuery()) {
                    assertThat(result.next()).isTrue();
                    assertThat(result.getString(1)).isEqualTo("OPERATIONAL_REVIEW");
                }
            }
            insert.setObject(1, UUID.randomUUID());
            insert.setString(3, "ACCOUNT_CLOSURE");
            insert.setString(5, "CUSTOMER_REQUEST");
            assertThat(insert.executeUpdate()).isEqualTo(1);
            insert.setObject(1, UUID.randomUUID());
            insert.setString(3, "ACCOUNT_UNBLOCKING");
            assertThatThrownBy(insert::executeUpdate).isInstanceOfSatisfying(PSQLException.class,
                    failure -> assertThat(failure.getSQLState()).isEqualTo("23514"));
        }
        assertThat(jdbc.queryForObject("""
                SELECT has_table_privilege(current_user, c.oid, 'SELECT')
                   AND has_table_privilege(current_user, c.oid, 'INSERT')
                   AND NOT has_table_privilege(current_user, c.oid, 'UPDATE')
                   AND NOT has_table_privilege(current_user, c.oid, 'DELETE')
                   AND NOT has_table_privilege(current_user, c.oid, 'TRUNCATE')
                FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = ? AND c.relname = 'audit_events'
                """, Boolean.class, schema)).isTrue();
    }

    @Test
    void statusHttpReturnsHistoricalSuccessAndMapsBusinessRefusals() {
        UUID id = createStatusAccount(false);
        UUID closed = new TransactionTemplate(transactionManager).execute(status -> {
            var account = new BankAccount(UUID.randomUUID(), numbers.nextAccountNumber(), UUID.randomUUID(), NOW);
            account.close(UUID.randomUUID(), NOW);
            return accounts.save(account).getId();
        });
        UUID agent = allowStatusChanges();
        var mvc = accountMvc();
        asAuditActor(agent, "AGENT", () -> {
            statusHttp(mvc, id, "block", "http-block-original", "OPERATIONAL_REVIEW", 200, "BLOCKED");
            statusHttp(mvc, id, "block", "http-block-distinct", "OPERATIONAL_REVIEW", 409, "ACCOUNT_ALREADY_BLOCKED");
            statusHttp(mvc, id, "unblock", "http-unblock-original", "REVIEW_COMPLETED", 200, "ACTIVE");
            statusHttp(mvc, id, "block", "http-block-original", "OPERATIONAL_REVIEW", 200, "BLOCKED");
            statusHttp(mvc, id, "block", "http-block-original", "SUSPECTED_ACCOUNT_MISUSE", 409, "IDEMPOTENCY_CONFLICT");
            statusHttp(mvc, id, "unblock", "http-unblock-distinct", "REVIEW_COMPLETED", 409, "ACCOUNT_ALREADY_ACTIVE");
            statusHttp(mvc, closed, "block", "http-block-closed", "OPERATIONAL_REVIEW", 409, "ACCOUNT_CLOSED");
            statusHttp(mvc, closed, "unblock", "http-unblock-closed", "REVIEW_COMPLETED", 409, "ACCOUNT_CLOSED");
            statusHttp(mvc, UUID.randomUUID(), "block", "http-missing-account", "OPERATIONAL_REVIEW", 404, "ACCOUNT_NOT_FOUND");
        });
        assertFinancialState(id, FundingSourceStatus.ACTIVE, "1000", "100");
        assertThat(statusSuccesses(agent)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_records WHERE actor_id = ?", Integer.class,
                agent.toString())).isEqualTo(2);
    }

    private static void statusHttp(MockMvc mvc, UUID id, String action, String key, String reason,
                                   int httpStatus, String value) {
        try {
            var result = mvc.perform(patch("/api/accounts/{id}/{action}", id, action)
                    .header("Idempotency-Key", key).contentType("application/json")
                    .content("{\"reason\":\"" + reason + "\"}")).andExpect(status().is(httpStatus));
            if (httpStatus == 200) {
                result.andExpect(jsonPath("$.accountId").value(id.toString()))
                        .andExpect(jsonPath("$.status").value(value))
                        .andExpect(jsonPath("$.length()").value(2));
            } else {
                result.andExpect(jsonPath("$.code").value(value))
                        .andExpect(jsonPath("$.timestamp").isString());
            }
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    @Test
    void replaysHistoricalBlockAfterUnblockingWithoutChangingTheAccount() {
        UUID account = createStatusAccount(false);
        UUID agent = allowStatusChanges();
        asAuditActor(agent, "AGENT", () -> {
            assertThat(block(account, "historical-block-key").status()).isEqualTo(FundingSourceStatus.BLOCKED);
            assertThat(unblock(account, "historical-unblock-key").status()).isEqualTo(FundingSourceStatus.ACTIVE);
            assertThat(block(account, "historical-block-key").status()).isEqualTo(FundingSourceStatus.BLOCKED);
            assertThatThrownBy(() -> bankAccounts.blockAccount(account, AccountBlockReason.SUSPECTED_ACCOUNT_MISUSE,
                    "historical-block-key")).isInstanceOf(IdempotencyConflictException.class);
            assertThatThrownBy(() -> unblock(account, "fresh-unblock-key")).isInstanceOfSatisfying(
                    AccountStatusException.class, error -> assertThat(error.code())
                            .isEqualTo(AccountStatusException.Code.ACCOUNT_ALREADY_ACTIVE));
        });
        assertFinancialState(account, FundingSourceStatus.ACTIVE, "1000", "100");
        assertThat(jdbc.queryForList("""
                SELECT business_reason_code FROM audit_events WHERE actor_id = ? AND outcome = 'SUCCESS'
                """, String.class, agent)).containsExactlyInAnyOrder("OPERATIONAL_REVIEW", "REVIEW_COMPLETED");
        assertThat(statusSuccesses(agent)).isEqualTo(2);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false,true", "false,false", "true,true", "true,false"})
    void serializesConcurrentEquivalentOrDistinctStatusRequests(boolean unblock, boolean sameKey) throws Exception {
        UUID id = createStatusAccount(unblock);
        UUID agent = allowStatusChanges();
        var pending = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var a = workers.submit(() -> raceStatus(agent, id, unblock, "concurrent-status-key", pending));
            var b = workers.submit(() -> raceStatus(agent, id, unblock,
                    sameKey ? "concurrent-status-key" : "distinct-status-key", pending));
            var outcomes = List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS));
            assertThat(outcomes.stream().filter(AccountStatusChange.class::isInstance).count())
                    .isEqualTo(sameKey ? 2L : 1L);
            if (!sameKey) {
                assertThat(outcomes).anyMatch(outcome -> outcome == (unblock
                        ? AccountStatusException.Code.ACCOUNT_ALREADY_ACTIVE
                        : AccountStatusException.Code.ACCOUNT_ALREADY_BLOCKED));
            }
        }
        assertThat(statusSuccesses(agent)).isEqualTo(1);
        assertFinancialState(id, unblock ? FundingSourceStatus.ACTIVE : FundingSourceStatus.BLOCKED, "1000", "100");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"reserve", "capture", "release", "unblock"})
    void statusOperationWaitsForTheRootLockAndObservesThePriorChange(String operation) throws Exception {
        UUID id = createStatusAccount(false);
        UUID agent = allowStatusChanges();
        var transaction = new TransactionTemplate(transactionManager);
        var locked = new CompletableFuture<Integer>();
        var finish = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> transaction.executeWithoutResult(status -> {
                var source = fundingSources.findByIdForUpdate(id).orElseThrow();
                locked.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                awaitBankAccountLatch(finish);
                switch (operation) {
                    case "reserve" -> source.reserve(new BigDecimal("200"));
                    case "capture" -> source.capture(new BigDecimal("40"));
                    case "release" -> source.release(new BigDecimal("40"));
                    case "unblock" -> source.block();
                    default -> throw new AssertionError(operation);
                }
            }));
            try {
                int blocker = locked.get(8, TimeUnit.SECONDS);
                var second = workers.submit(() -> raceStatus(agent, id, operation.equals("unblock"),
                        "wait-for-account-root", new CyclicBarrier(1)));
                awaitBlockedStatusQuery(blocker);
                finish.countDown();
                first.get(10, TimeUnit.SECONDS);
                assertThat(second.get(10, TimeUnit.SECONDS)).isInstanceOf(AccountStatusChange.class);
            } finally {
                finish.countDown();
            }
        }
        switch (operation) {
            case "reserve" -> assertFinancialState(id, FundingSourceStatus.BLOCKED, "1000", "300");
            case "capture" -> assertFinancialState(id, FundingSourceStatus.BLOCKED, "960", "60");
            case "release" -> assertFinancialState(id, FundingSourceStatus.BLOCKED, "1000", "60");
            case "unblock" -> assertFinancialState(id, FundingSourceStatus.ACTIVE, "1000", "100");
            default -> throw new AssertionError(operation);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"reserve", "capture", "release"})
    void financialOperationWaitsForBlockAndAppliesBlockedRules(String operation) throws Exception {
        UUID id = createStatusAccount(false);
        var transaction = new TransactionTemplate(transactionManager);
        var locked = new CompletableFuture<Integer>();
        var finish = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> transaction.executeWithoutResult(status -> {
                fundingSources.findByIdForUpdate(id).orElseThrow().block();
                locked.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                awaitBankAccountLatch(finish);
            }));
            try {
                int blocker = locked.get(8, TimeUnit.SECONDS);
                var second = workers.submit(() -> transaction.executeWithoutResult(status -> {
                    var source = fundingSources.findByIdForUpdate(id).orElseThrow();
                    assertThat(source.getStatus()).isEqualTo(FundingSourceStatus.BLOCKED);
                    switch (operation) {
                        case "reserve" -> assertThatThrownBy(() -> source.reserve(BigDecimal.ONE))
                                .isInstanceOf(IllegalStateException.class);
                        case "capture" -> source.capture(new BigDecimal("40"));
                        case "release" -> source.release(new BigDecimal("40"));
                        default -> throw new AssertionError(operation);
                    }
                }));
                awaitBlockedStatusQuery(blocker);
                finish.countDown();
                first.get(10, TimeUnit.SECONDS);
                second.get(10, TimeUnit.SECONDS);
            } finally {
                finish.countDown();
            }
        }
        assertFinancialState(id, FundingSourceStatus.BLOCKED, operation.equals("capture") ? "960" : "1000",
                operation.equals("reserve") ? "100" : "60");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"audit_events", "idempotency_records"})
    void rollsBackBlockWhenAnAtomicWriteFails(String table, CapturedOutput output) throws SQLException {
        UUID id = createStatusAccount(false);
        UUID agent = allowStatusChanges();
        try (var connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("REVOKE INSERT ON " + table + " FROM issuer_core_app");
            try {
                var mvc = accountMvc();
                asAuditActor(agent, "AGENT", () -> statusHttp(mvc, id, "block", "status-rollback-key",
                        "OPERATIONAL_REVIEW", 503, "ACCOUNT_OPERATION_UNAVAILABLE"));
            } finally {
                statement.execute("GRANT INSERT ON " + table + " TO issuer_core_app");
            }
        }
        assertFinancialState(id, FundingSourceStatus.ACTIVE, "1000", "100");
        assertThat(statusSuccesses(agent)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_records WHERE actor_id = ?", Integer.class,
                agent.toString())).isZero();
        assertThat(output.getAll()).doesNotContain("fictional-bearer", "status-rollback-key", "permission denied");
    }

    private UUID createStatusAccount(boolean blocked) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            var account = new BankAccount(UUID.randomUUID(), numbers.nextAccountNumber(), UUID.randomUUID(), NOW);
            account.credit(new BigDecimal("1000"));
            account.reserve(new BigDecimal("100"));
            if (blocked) {
                account.block();
            }
            return accounts.save(account).getId();
        });
    }

    private UUID allowStatusChanges() {
        UUID agent = UUID.randomUUID();
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(agent, "AGENT")));
        return agent;
    }

    private AccountStatusChange block(UUID id, String key) {
        return bankAccounts.blockAccount(id, AccountBlockReason.OPERATIONAL_REVIEW, key);
    }

    private AccountStatusChange unblock(UUID id, String key) {
        return bankAccounts.unblockAccount(id, AccountUnblockReason.REVIEW_COMPLETED, key);
    }

    private Object raceStatus(UUID agent, UUID id, boolean unblock, String key, CyclicBarrier pending) {
        var previous = new java.util.concurrent.atomic.AtomicReference<>();
        asAuditActor(agent, "AGENT", () -> {
            await(pending);
            try {
                previous.set(unblock ? unblock(id, key) : block(id, key));
            } catch (AccountStatusException failure) {
                previous.set(failure.code());
            }
        });
        return previous.get();
    }

    private void awaitBlockedStatusQuery(int blocker) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(7);
        do {
            if (Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (
                        SELECT FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid))
                        AND lower(query) LIKE '%select id from funding_sources%for update%'
                    )
                    """, Boolean.class, blocker))) {
                return;
            }
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Expected an independent connection waiting on the root lock");
    }

    private int statusSuccesses(UUID agent) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE actor_id = ? AND outcome = 'SUCCESS'
                AND action IN ('ACCOUNT_BLOCKING', 'ACCOUNT_UNBLOCKING')
                """, Integer.class, agent);
    }

    private void assertFinancialState(UUID id, FundingSourceStatus status, String booked, String reserved) {
        var account = accounts.findById(id).orElseThrow();
        assertThat(account.getStatus()).isEqualTo(status);
        assertThat(account.getBookedBalance()).isEqualByComparingTo(booked);
        assertThat(account.getReservedAmount()).isEqualByComparingTo(reserved);
    }

    @Test
    void accountConsultationsEnforceOwnershipAndCommitAuditBeforeReturning() {
        UUID agent = UUID.randomUUID();
        UUID holder = verifiedOpeningClient(agent);
        UUID otherClient = UUID.randomUUID();
        allowOpening(agent, holder);
        var opened = new java.util.concurrent.atomic.AtomicReference<BankAccountService.OpenedAccount>();
        asAuditActor(agent, "AGENT", () -> opened.set(bankAccounts.openAccount(holder, "audit-view-opening-key")));
        UUID id = opened.get().id();
        Long version = accounts.findById(id).orElseThrow().getVersion();
        int idempotencyCount = jdbc.queryForObject("SELECT count(*) FROM idempotency_records", Integer.class);
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(holder, "CLIENT")));
        asAuditActor(holder, "CLIENT", () -> {
            assertThat(bankAccounts.getMyAccounts()).extracting(AccountView::id).containsExactly(id);
            assertThat(bankAccounts.getAccount(id).clientId()).isEqualTo(holder);
            assertThat(bankAccounts.getBalance(id).availableBalance()).isZero();
        });
        assertThat(auditCount(holder)).isZero();
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(otherClient, "CLIENT")));
        asAuditActor(otherClient, "CLIENT", () -> {
            assertThat(bankAccounts.getMyAccounts()).isEmpty();
            assertThatThrownBy(() -> bankAccounts.getBalance(id)).isInstanceOfSatisfying(
                    BankAccountReadException.class, error -> assertThat(error.getStatusCode().value()).isEqualTo(404));
        });
        assertThat(jdbc.queryForObject("SELECT outcome FROM audit_events WHERE actor_id = ?", String.class, otherClient))
                .isEqualTo("REJECTED");
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(agent, "AGENT")));
        when(openingAccess.findTarget(holder)).thenReturn(Optional.of(new AccountOpeningAccess.Target("CLIENT", "BLOCKED")));
        asAuditActor(agent, "AGENT", () -> {
            assertThat(bankAccounts.getClientAccounts(holder)).extracting(AccountView::id).containsExactly(id);
            assertThat(bankAccounts.getAccount(id).id()).isEqualTo(id);
            assertThat(bankAccounts.getBalance(id).accountId()).isEqualTo(id);
            assertThat(jdbc.queryForList("SELECT action FROM audit_events WHERE actor_id = ?", String.class, agent))
                    .containsExactlyInAnyOrder("ACCOUNT_OPENING", "ACCOUNT_LIST_VIEW", "ACCOUNT_VIEW", "ACCOUNT_BALANCE_VIEW");
        });
        assertThat(accounts.findById(id).orElseThrow().getVersion()).isEqualTo(version);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_records", Integer.class))
                .isEqualTo(idempotencyCount);
        assertThat(jdbc.queryForList("""
                SELECT transaction_id FROM audit_events WHERE actor_id = ? AND action <> 'ACCOUNT_OPENING'
                """, String.class, agent)).containsOnlyNulls();
    }

    @Test
    void agentConsultationFailsClosedAndDoesNotLeakTheAuditError(CapturedOutput output) throws SQLException {
        UUID agent = UUID.randomUUID();
        UUID id = createFundedAccount(new TransactionTemplate(transactionManager));
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(agent, "AGENT")));
        try (var connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("REVOKE INSERT ON audit_events FROM issuer_core_app");
            try {
                asAuditActor(agent, "AGENT", () -> assertThatThrownBy(() -> bankAccounts.getBalance(id))
                        .isInstanceOfSatisfying(BankAccountReadException.class, error -> {
                            assertThat(error.getStatusCode().value()).isEqualTo(503);
                            assertThat(error.getCause()).isNull();
                        }));
            } finally {
                statement.execute("GRANT INSERT ON audit_events TO issuer_core_app");
            }
        }
        assertThat(output.getAll()).contains("Consultation audit could not be recorded")
                .doesNotContain("permission denied for table audit_events", "fictional-bearer");
        assertThat(auditCount(agent)).isZero();
    }

    @Test
    void v11PreservesExistingAuditEventsAndApplicationPrivileges() throws SQLException {
        String schema = "audit_upgrade_" + UUID.randomUUID().toString().replace("-", "");
        var migrations = org.flywaydb.core.Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .schemas(schema).defaultSchema(schema)
                .locations("classpath:db/migration", "classpath:db/postgresql");
        migrations.target("10").load().migrate();
        UUID oldId = UUID.randomUUID();
        try (var connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var insert = connection.prepareStatement("""
                     INSERT INTO %s.audit_events
                         (id, actor_id, actor_role, action, resource_type, resource_id, occurred_at, outcome)
                     VALUES (?, ?, 'AGENT', 'ACCOUNT_OPENING', 'BANK_ACCOUNT', ?, CURRENT_TIMESTAMP, 'SUCCESS')
                     """.formatted(schema))) {
            insert.setObject(1, oldId);
            insert.setObject(2, UUID.randomUUID());
            insert.setObject(3, UUID.randomUUID());
            assertThat(insert.executeUpdate()).isEqualTo(1);
        }
        assertThat(migrations.target("11").load().migrate().migrationsExecuted).isEqualTo(1);
        try (var connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var query = connection.prepareStatement(
                     "SELECT action, outcome FROM " + schema + ".audit_events WHERE id = ?")) {
            query.setObject(1, oldId);
            try (var results = query.executeQuery()) {
                assertThat(results.next()).isTrue();
                assertThat(results.getString("action")).isEqualTo("ACCOUNT_OPENING");
                assertThat(results.getString("outcome")).isEqualTo("SUCCESS");
            }
        }
        assertThat(jdbc.queryForObject("""
                SELECT has_table_privilege(current_user, c.oid, 'SELECT')
                   AND has_table_privilege(current_user, c.oid, 'INSERT')
                   AND NOT has_table_privilege(current_user, c.oid, 'UPDATE')
                   AND NOT has_table_privilege(current_user, c.oid, 'DELETE')
                   AND NOT has_table_privilege(current_user, c.oid, 'TRUNCATE')
                FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = ? AND c.relname = 'audit_events'
                """, Boolean.class, schema)).isTrue();
    }

    @Test
    void v12KeepsHistoricalBlocksAndConstrainsNewBusinessReasonValues() throws SQLException {
        String schema = "audit_v12_" + UUID.randomUUID().toString().replace("-", "");
        var migrations = org.flywaydb.core.Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .schemas(schema).defaultSchema(schema)
                .locations("classpath:db/migration", "classpath:db/postgresql");
        migrations.target("11").load().migrate();
        UUID id = UUID.randomUUID();
        try (var connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            try (var insert = connection.prepareStatement("""
                    INSERT INTO %s.audit_events
                        (id, actor_id, actor_role, action, resource_type, resource_id, occurred_at, outcome)
                    VALUES (?, ?, 'AGENT', 'ACCOUNT_BLOCKING', 'BANK_ACCOUNT', ?, CURRENT_TIMESTAMP, 'SUCCESS')
                    """.formatted(schema))) {
                insert.setObject(1, id);
                insert.setObject(2, UUID.randomUUID());
                insert.setObject(3, UUID.randomUUID());
                assertThat(insert.executeUpdate()).isEqualTo(1);
            }
            assertThat(migrations.target("12").load().migrate().migrationsExecuted).isEqualTo(1);
            try (var statement = connection.createStatement();
                 var result = statement.executeQuery("SELECT action, business_reason_code FROM " + schema + ".audit_events")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getString(1)).isEqualTo("ACCOUNT_BLOCKING");
                assertThat(result.getString(2)).isNull();
            }
            try (var update = connection.prepareStatement("UPDATE " + schema
                    + ".audit_events SET business_reason_code = 'REVIEW_COMPLETED' WHERE id = ?")) {
                update.setObject(1, id);
                assertThatThrownBy(update::executeUpdate).isInstanceOfSatisfying(PSQLException.class,
                        failure -> assertThat(failure.getSQLState()).isEqualTo("23514"));
            }
        }
        assertThat(jdbc.queryForObject("""
                SELECT has_table_privilege(current_user, c.oid, 'SELECT')
                   AND has_table_privilege(current_user, c.oid, 'INSERT')
                   AND NOT has_table_privilege(current_user, c.oid, 'UPDATE')
                   AND NOT has_table_privilege(current_user, c.oid, 'DELETE')
                   AND NOT has_table_privilege(current_user, c.oid, 'TRUNCATE')
                FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = ? AND c.relname = 'audit_events'
                """, Boolean.class, schema)).isTrue();
    }

    @Test
    void pagedConsultationKeepsOneSnapshotDuringAConcurrentOpening() {
        UUID agent = UUID.randomUUID();
        UUID holder = verifiedOpeningClient(agent);
        allowOpening(agent, holder);
        jdbc.update("""
                INSERT INTO funding_sources (id, holder_id, booked_balance, reserved_amount, currency, status, version)
                SELECT gen_random_uuid(), ?, 0, 0, 'MAD', 'ACTIVE', 0 FROM generate_series(1, 101)
                """, holder);
        jdbc.update("""
                INSERT INTO bank_accounts (id, account_number, opened_by, opened_at)
                SELECT id, 'CPT-' || (900000000000 + row_number() OVER (ORDER BY id))::text, ?, ?
                FROM funding_sources WHERE holder_id = ?
                """, agent, java.sql.Timestamp.from(NOW), holder);
        var observedRepository = mock(BankAccountRepository.class, AdditionalAnswers.delegatesTo(accounts));
        var newAccount = new java.util.concurrent.atomic.AtomicReference<UUID>();
        doAnswer(call -> {
            org.springframework.data.domain.Pageable page = call.getArgument(1);
            var result = accounts.findByHolderIdOrderByOpenedAtDescIdAsc(holder, page);
            if (page.getPageNumber() == 0) {
                assertThat(jdbc.queryForObject("SHOW transaction_isolation", String.class)).isEqualTo("repeatable read");
                assertThat(jdbc.queryForObject("SHOW transaction_read_only", String.class)).isEqualTo("on");
                try (var worker = Executors.newSingleThreadExecutor()) {
                    worker.submit(() -> asAuditActor(agent, "AGENT", () -> newAccount.set(
                            bankAccounts.openAccount(holder, "concurrent-list-opening-key").id())))
                            .get(12, TimeUnit.SECONDS);
                }
            }
            return result;
        }).when(observedRepository).findByHolderIdOrderByOpenedAtDescIdAsc(
                org.mockito.ArgumentMatchers.eq(holder), any());
        var consultation = new BankAccountConsultation(openingAccess, observedRepository, auditWriter, transactionManager,
                ledgerEntries);
        var service = new BankAccountService(openingAccess, repository, accounts, numbers, idempotency, auditWriter,
                Clock.systemUTC(), consultation, mock(BankAccountStatusOperations.class), mock(BankAccountClosure.class));
        asAuditActor(agent, "AGENT", () -> {
            var snapshot = service.getClientAccounts(holder).stream().map(AccountView::id).toList();
            assertThat(snapshot).hasSize(101).doesNotHaveDuplicates().doesNotContain(newAccount.get());
            assertThat(bankAccounts.getClientAccounts(holder)).hasSize(102)
                    .first().extracting(AccountView::id).isEqualTo(newAccount.get());
            assertThat(snapshot).containsExactlyElementsOf(jdbc.queryForList("""
                    SELECT a.id FROM bank_accounts a JOIN funding_sources f ON a.id = f.id
                    WHERE f.holder_id = ? AND a.id <> ? ORDER BY a.opened_at DESC, a.id ASC
                    """, UUID.class, holder, newAccount.get()));
        });
    }

    @Test
    void realOpeningReplaysTheOriginalResultAfterClientBlockingAndAccountClosure() {
        UUID agent = UUID.randomUUID();
        UUID client = verifiedOpeningClient(agent);
        allowOpening(agent, client);
        asAuditActor(agent, "AGENT", () -> {
            var opened = bankAccounts.openAccount(client, "opening-replay-key");
            var another = bankAccounts.openAccount(client, "opening-second-key");
            assertThat(another.accountNumber()).isNotEqualTo(opened.accountNumber());
            assertThat(opened.bookedBalance()).isZero();
            assertThat(opened.reservedAmount()).isZero();
            assertThat(opened.currency().getCurrencyCode()).isEqualTo("MAD");
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                var account = accounts.findById(opened.id()).orElseThrow();
                assertThat(account.getOpenedBy()).isEqualTo(agent);
                assertThat(account.getOpenedAt()).isEqualTo(opened.openedAt());
                account.close(agent, opened.openedAt().plusSeconds(1));
            });
            when(openingAccess.findTarget(client)).thenReturn(Optional.of(new AccountOpeningAccess.Target("CLIENT", "BLOCKED")));
            assertThat(bankAccounts.openAccount(client, "opening-replay-key")).isEqualTo(opened);
            assertThat(accounts.findById(opened.id()).orElseThrow().getStatus()).isEqualTo(FundingSourceStatus.CLOSED);
            assertThat(openingSuccessCount(agent)).isEqualTo(2);
            when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(agent, "ADMIN")));
            assertThatThrownBy(() -> bankAccounts.openAccount(client, "opening-replay-key"))
                    .isInstanceOf(AccessDeniedException.class);
        });
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void openingScopeSerializesConcurrentRequests(boolean sameClient) throws Exception {
        UUID agent = UUID.randomUUID();
        UUID firstClient = verifiedOpeningClient(agent);
        UUID secondClient = sameClient ? firstClient : verifiedOpeningClient(agent);
        var ready = new CyclicBarrier(2);
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(agent, "AGENT")));
        when(openingAccess.findTarget(any())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            await(ready);
            return Optional.of(new AccountOpeningAccess.Target("CLIENT", "ACTIVE"));
        });
        var mvc = accountMvc();
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> openConcurrently(mvc, agent, firstClient));
            var second = workers.submit(() -> openConcurrently(mvc, agent, secondClient));
            var a = first.get(15, TimeUnit.SECONDS).getResponse();
            var b = second.get(15, TimeUnit.SECONDS).getResponse();
            if (sameClient) {
                assertThat(List.of(a.getStatus(), b.getStatus())).containsExactly(201, 201);
                assertThat(a.getContentAsString()).isEqualTo(b.getContentAsString());
            } else {
                assertThat(List.of(a.getStatus(), b.getStatus())).containsExactlyInAnyOrder(201, 409);
                var refusal = a.getStatus() == 409 ? a : b;
                assertThat(refusal.getContentAsString()).contains("IDEMPOTENCY_CONFLICT")
                        .doesNotContain("opening-concurrent-key", "fictional-bearer", "SQL");
            }
        }
        assertThat(openingSuccessCount(agent)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM funding_sources WHERE holder_id IN (?, ?)",
                Integer.class, firstClient, secondClient)).isEqualTo(1);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"audit_events", "idempotency_records"})
    void openingRollsBackWhenAnAtomicInsertIsDenied(String table) throws SQLException {
        UUID agent = UUID.randomUUID();
        UUID client = verifiedOpeningClient(agent);
        allowOpening(agent, client);
        try (var connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("REVOKE INSERT ON " + table + " FROM issuer_core_app");
            try {
                asAuditActor(agent, "AGENT", () -> assertThatThrownBy(
                        () -> bankAccounts.openAccount(client, "opening-rollback-key")).isInstanceOf(RuntimeException.class));
            } finally {
                statement.execute("GRANT INSERT ON " + table + " TO issuer_core_app");
            }
        }
        assertThat(openingSuccessCount(agent)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM funding_sources WHERE holder_id = ?", Integer.class, client))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_records WHERE actor_id = ?",
                Integer.class, agent.toString())).isZero();
    }

    private MvcResult openConcurrently(MockMvc mvc, UUID agent, UUID client) throws Exception {
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                new UserProfile(agent, "AGENT"), "fictional-bearer", List.of()));
        SecurityContextHolder.setContext(context);
        try {
            return openAccountHttp(mvc, client, "opening-concurrent-key");
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private UUID verifiedOpeningClient(UUID agent) {
        UUID client = UUID.randomUUID();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            var identity = new IdentityVerification(client);
            identity.approve(agent, NOW);
            repository.saveAndFlush(identity);
        });
        return client;
    }

    private void allowOpening(UUID agent, UUID client) {
        when(openingAccess.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(agent, "AGENT")));
        when(openingAccess.findTarget(client)).thenReturn(Optional.of(new AccountOpeningAccess.Target("CLIENT", "ACTIVE")));
    }

    private int openingSuccessCount(UUID agent) {
        return jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE actor_id = ? AND outcome = 'SUCCESS'",
                Integer.class, agent);
    }

    @Test
    void rollsBackSuccessWithTheBusinessMutationAndRecordsTheFailureAfterwards() {
        var transaction = new TransactionTemplate(transactionManager);
        UUID id = createFundedAccount(transaction);
        UUID agent = UUID.randomUUID();
        asAuditActor(agent, "AGENT", () -> {
            assertThatThrownBy(() -> auditWriter.recordStatusChange(AuditAction.ACCOUNT_BLOCKING, id,
                    AuditBusinessReason.OPERATIONAL_REVIEW))
                    .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
            transaction.executeWithoutResult(status -> {
                accounts.findById(id).orElseThrow().block();
                auditWriter.recordStatusChange(AuditAction.ACCOUNT_BLOCKING, id, AuditBusinessReason.OPERATIONAL_REVIEW);
                assertThat(auditWriter.recordFailedAttempt(
                        AuditAction.ACCOUNT_BLOCKING, id, null, AuditReasonCode.TECHNICAL_FAILURE)).isFalse();
                status.setRollbackOnly();
            });
            assertThat(auditCount(agent)).isZero();
            assertThat(auditWriter.recordFailedAttempt(
                    AuditAction.ACCOUNT_BLOCKING, id, null, AuditReasonCode.TECHNICAL_FAILURE)).isTrue();
        });
        assertThat(accounts.findById(id).orElseThrow().isActive()).isTrue();
        assertThat(jdbc.queryForObject("SELECT outcome FROM audit_events WHERE actor_id = ?", String.class, agent))
                .isEqualTo("FAILURE");
    }

    @Test
    void refusesToCommitBusinessChangesWhenAuditInsertIsUnavailable() throws SQLException {
        var transaction = new TransactionTemplate(transactionManager);
        UUID id = createFundedAccount(transaction);
        try (var connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("REVOKE INSERT ON audit_events FROM issuer_core_app");
            try {
                asAuditActor(UUID.randomUUID(), "AGENT", () ->
                        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
                            accounts.findById(id).orElseThrow().block();
                            auditWriter.recordStatusChange(AuditAction.ACCOUNT_BLOCKING, id,
                                    AuditBusinessReason.OPERATIONAL_REVIEW);
                        })).isInstanceOf(IllegalStateException.class).hasMessage("Success audit could not be recorded"));
            } finally {
                statement.execute("GRANT INSERT ON audit_events TO issuer_core_app");
            }
        }
        assertThat(accounts.findById(id).orElseThrow().isActive()).isTrue();
    }

    @Test
    void allowsAuditInsertAndReadButDeniesModificationDeletionAndTruncation() {
        UUID agent = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        asAuditActor(agent, "AGENT", () -> assertThat(auditWriter.recordFailedAttempt(
                AuditAction.ACCOUNT_OPENING, target, null, AuditReasonCode.BUSINESS_RULE_REJECTED)).isTrue());
        assertThat(jdbc.queryForObject("SELECT resource_type FROM audit_events WHERE actor_id = ?", String.class, agent))
                .isEqualTo("CLIENT");
        for (String sql : List.of("UPDATE audit_events SET outcome = 'FAILURE' WHERE 1 = 0",
                "DELETE FROM audit_events WHERE 1 = 0", "TRUNCATE audit_events")) {
            assertThatThrownBy(() -> jdbc.execute(sql)).rootCause().isInstanceOfSatisfying(PSQLException.class,
                    failure -> assertThat(failure.getSQLState()).isEqualTo("42501"));
        }
    }

    @Test
    void auditReadRequiresAdminAndSupportsAllFiltersAndStablePagination() {
        UUID agent = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        String correlation = "Acquirer-Audit-" + UUID.randomUUID();
        var filters = new AuditEventFilter(agent, AuditActorRole.AGENT, AuditAction.ACCOUNT_CLOSURE,
                AuditResourceType.BANK_ACCOUNT, target, AuditOutcome.REJECTED, correlation,
                Instant.now().minusSeconds(60), Instant.now().plusSeconds(60));
        asAuditActor(agent, "AGENT", () -> {
            for (int i = 0; i < 2; i++) {
                assertThat(auditWriter.recordFailedAttempt(
                        AuditAction.ACCOUNT_CLOSURE, target, correlation, AuditReasonCode.BUSINESS_RULE_REJECTED)).isTrue();
            }
            assertThat(auditWriter.recordFailedAttempt(AuditAction.ACCOUNT_BLOCKING, target, correlation,
                    AuditReasonCode.BUSINESS_RULE_REJECTED)).isTrue();
            assertThatThrownBy(() -> auditReader.find(filters, 0, 10)).isInstanceOf(AccessDeniedException.class);
        });
        asAuditActor(UUID.randomUUID(), "ADMIN", () -> {
            var all = auditReader.find(filters, 0, 10);
            assertThat(all).hasSize(2).allMatch(event -> correlation.equals(event.transactionId()));
            assertThat(auditReader.find(filters, 0, 1)).containsExactly(all.get(0));
            assertThat(auditReader.find(filters, 1, 1)).containsExactly(all.get(1));
            assertThat(auditReader.findPage(filters, 0, 1)).containsExactlyElementsOf(all);
            assertThat(auditReader.findPage(filters, 0, 100)).containsExactlyElementsOf(all);
            assertThat(auditReader.findById(all.getFirst().id())).contains(all.getFirst());
            assertThat(auditReader.findById(UUID.randomUUID())).isEmpty();
            assertThatThrownBy(() -> auditReader.find(filters, 0, 101))
                    .isInstanceOf(IllegalArgumentException.class);
        });
    }

    @Test
    void concurrentSameKeyAndReplayCommitOnlyOneAccountAndOneSuccessEvent() throws Exception {
        UUID agent = UUID.randomUUID();
        UUID holder = UUID.randomUUID();
        var ready = new CyclicBarrier(2);
        var request = new Request(agent.toString(), "TEST_AUDITED_ACCOUNT_OPENING", holder.toString(),
                "audit-concurrent-key", "open-test-account", NOW);
        java.util.concurrent.Callable<Response> open = () -> {
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    new UserProfile(agent, "AGENT"), "fictional-bearer", List.of()));
            SecurityContextHolder.setContext(context);
            try {
                return idempotency.execute(request, () -> {
                    var account = accounts.save(new BankAccount(holder, numbers.nextAccountNumber(), agent, NOW));
                    auditWriter.recordSuccess(AuditAction.ACCOUNT_OPENING, account.getId(), null);
                    await(ready);
                    return new Response(201, account.getId().toString());
                });
            } finally {
                SecurityContextHolder.clearContext();
            }
        };
        Response winner;
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(open);
            var second = workers.submit(open);
            winner = first.get(12, TimeUnit.SECONDS);
            assertThat(second.get(12, TimeUnit.SECONDS)).isEqualTo(winner);
        }
        assertThat(idempotency.execute(request, () -> {
            throw new AssertionError("Replay must not invoke the business callback");
        })).isEqualTo(winner);
        assertThat(auditCount(agent)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM funding_sources WHERE holder_id = ?", Integer.class, holder))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT resource_id FROM audit_events WHERE actor_id = ?", UUID.class, agent))
                .isEqualTo(UUID.fromString(winner.snapshot()));
    }

    private int auditCount(UUID actor) {
        return jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE actor_id = ?", Integer.class, actor);
    }

    private static void asAuditActor(UUID actor, String role, Runnable task) {
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                new UserProfile(actor, role), "fictional-bearer", List.of()));
        SecurityContextHolder.setContext(context);
        try {
            task.run();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    @Transactional
    void persistsAndClosesABankAccountAcrossBothTablesWithTheApplicationRole() {
        var account = new BankAccount(UUID.randomUUID(), "CPT-000000000100", UUID.randomUUID(), NOW);
        entityManager.persist(account);
        entityManager.flush();
        UUID id = account.getId();
        Long initialVersion = account.getVersion();
        assertThat(jdbc.queryForObject("""
                SELECT a.id FROM bank_accounts a JOIN funding_sources f ON f.id = a.id WHERE a.id = ?
                """, UUID.class, id)).isEqualTo(id);
        entityManager.clear();

        var loaded = (BankAccount) fundingSources.findById(id).orElseThrow();
        assertThat(loaded.getAccountNumber()).isEqualTo(account.getAccountNumber());
        assertThat(loaded.getHolderId()).isEqualTo(account.getHolderId());
        assertThat(loaded.getBookedBalance()).isZero();
        assertThat(loaded.getReservedAmount()).isZero();
        UUID closer = UUID.randomUUID();
        loaded.close(closer, NOW.plusSeconds(1));
        entityManager.flush();
        entityManager.clear();

        var closed = (BankAccount) fundingSources.findById(id).orElseThrow();
        assertThat(closed.getStatus()).isEqualTo(FundingSourceStatus.CLOSED);
        assertThat(closed.getClosedBy()).isEqualTo(closer);
        assertThat(closed.getClosedAt()).isEqualTo(NOW.plusSeconds(1));
        assertThat(closed.getVersion()).isEqualTo(initialVersion + 1);
    }

    @Test
    void bankAccountMigrationEnforcesJoinNumberAndClosureConstraints() {
        UUID id = insertAccountFundingSource();
        UUID anotherId = insertAccountFundingSource();
        String insert = """
                INSERT INTO bank_accounts (id, account_number, opened_by, opened_at)
                VALUES (?, ?, ?, TIMESTAMP WITH TIME ZONE '2026-01-01 00:00:00+00')
                """;
        UUID agent = UUID.randomUUID();
        assertBankAccountSqlFailure(() -> jdbc.update(insert, UUID.randomUUID(), "CPT-000000000200", agent),
                "23503", "fk_bank_accounts_funding_source");
        assertBankAccountSqlFailure(() -> jdbc.update(insert, id, "CPT-00000000020A", agent),
                "23514", "ck_bank_accounts_number_format");
        assertThat(jdbc.update(insert, id, "CPT-000000000200", agent)).isEqualTo(1);
        assertBankAccountSqlFailure(() -> jdbc.update(insert, anotherId, "CPT-000000000200", agent),
                "23505", "uk_bank_accounts_account_number");
        assertBankAccountSqlFailure(() -> jdbc.update("UPDATE bank_accounts SET closed_by = ? WHERE id = ?", agent, id),
                "23514", "ck_bank_accounts_closure_pair");
        assertBankAccountSqlFailure(() -> jdbc.update("""
                UPDATE bank_accounts SET closed_by = ?, closed_at = opened_at - INTERVAL '1 second' WHERE id = ?
                """, agent, id), "23514", "ck_bank_accounts_closure_time");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM bank_accounts WHERE id = ?", id))
                .rootCause().isInstanceOfSatisfying(PSQLException.class,
                        failure -> assertThat(failure.getSQLState()).isEqualTo("42501"));
    }

    @Test
    void bankAccountSequenceIsBoundedAndApplicationRoleHasMinimalPrivileges() {
        assertThat(jdbc.queryForList("""
                SELECT privilege_type FROM information_schema.table_privileges
                WHERE table_schema = 'public' AND table_name = 'bank_accounts'
                  AND grantee = current_user AND is_grantable = 'NO'
                """, String.class)).containsExactlyInAnyOrder("SELECT", "INSERT", "UPDATE");
        assertThat(jdbc.queryForObject("""
                SELECT has_table_privilege(current_user, 'bank_accounts', 'DELETE')
                    OR has_table_privilege(current_user, 'bank_accounts', 'TRUNCATE')
                    OR has_sequence_privilege(current_user, 'bank_account_number_seq', 'SELECT')
                    OR has_sequence_privilege(current_user, 'bank_account_number_seq', 'UPDATE')
                """, Boolean.class)).isFalse();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM information_schema.sequences
                WHERE sequence_schema = 'public' AND sequence_name = 'bank_account_number_seq'
                  AND start_value = '1' AND minimum_value = '1' AND maximum_value = '999999999999'
                  AND increment = '1' AND cycle_option = 'NO'
                """, Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT nextval('bank_account_number_seq')", Long.class))
                .isBetween(1L, 999_999_999_999L);
    }

    @Test
    void generatesDistinctNumbersConcurrentlyAcrossTransactions() throws Exception {
        var transaction = new TransactionTemplate(transactionManager);
        var ready = new CyclicBarrier(4);
        try (var workers = Executors.newFixedThreadPool(4)) {
            var tasks = new ArrayList<Future<String>>();
            for (int i = 0; i < 4; i++) {
                tasks.add(workers.submit(() -> transaction.execute(status -> {
                    jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                    await(ready);
                    return numbers.nextAccountNumber();
                })));
            }
            var generated = new ArrayList<String>();
            for (var task : tasks) {
                generated.add(task.get(10, TimeUnit.SECONDS));
            }
            assertThat(generated).doesNotHaveDuplicates().allMatch(number -> number.matches("CPT-[0-9]{12}"));
        }
    }

    @Test
    void rootLockSerializesTwoReservationsAndReturnsUpdatedBalances() throws Exception {
        var transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        UUID id = createFundedAccount(transaction);
        var acquired = new CompletableFuture<Integer>();
        var attempting = new CompletableFuture<Integer>();
        var commit = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> transaction.executeWithoutResult(status -> {
                int pid = assertReadCommittedConnection();
                FundingSource source = fundingSources.findByIdForUpdate(id).orElseThrow();
                source.reserve(new BigDecimal("700"));
                assertThat(assertReadCommittedConnection()).isEqualTo(pid);
                acquired.complete(pid);
                awaitBankAccountLatch(commit);
            }));
            try {
                int firstPid = acquired.get(8, TimeUnit.SECONDS);
                var second = workers.submit(() -> transaction.executeWithoutResult(status -> {
                    jdbc.execute("SET LOCAL lock_timeout = '8s'");
                    int pid = assertReadCommittedConnection();
                    attempting.complete(pid);
                    FundingSource source = fundingSources.findByIdForUpdate(id).orElseThrow();
                    assertThat(assertReadCommittedConnection()).isEqualTo(pid);
                    assertThat(source.getReservedAmount()).isEqualByComparingTo("700");
                    assertThat(source.getAvailableBalance()).isEqualByComparingTo("300");
                    assertThatThrownBy(() -> source.reserve(new BigDecimal("700")))
                            .isInstanceOf(IllegalStateException.class).hasMessage("Insufficient available balance");
                }));
                int secondPid = attempting.get(5, TimeUnit.SECONDS);
                assertThat(secondPid).isNotEqualTo(firstPid);
                String sql = awaitBlockedSql(firstPid, secondPid);
                assertThat(sql).matches("(?i)select id from funding_sources where id = \\$1 for update");
                assertThat(second.isDone()).isFalse();
                commit.countDown();
                first.get(8, TimeUnit.SECONDS);
                second.get(8, TimeUnit.SECONDS);
            } finally {
                commit.countDown();
            }
        }
        var finalAccount = accounts.findById(id).orElseThrow();
        assertThat(finalAccount.getBookedBalance()).isEqualByComparingTo("1000");
        assertThat(finalAccount.getReservedAmount()).isEqualByComparingTo("700");
        assertThat(finalAccount.getAvailableBalance()).isEqualByComparingTo("300");
    }

    private int assertReadCommittedConnection() {
        assertThat(jdbc.queryForObject("SHOW transaction_isolation", String.class)).isEqualTo("read committed");
        return entityManager.unwrap(org.hibernate.Session.class).doReturningWork(connection -> {
            try (var statement = connection.createStatement();
                 var result = statement.executeQuery("SELECT pg_backend_pid()")) {
                result.next();
                int pid = result.getInt(1);
                assertThat(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class)).isEqualTo(pid);
                return pid;
            }
        });
    }

    @Test
    void refusesToLockAnAlreadyManagedSourceWithoutRefreshingOrDetachingIt() {
        var transaction = new TransactionTemplate(transactionManager);
        var independent = new TransactionTemplate(transactionManager);
        independent.setPropagationBehavior(Propagation.REQUIRES_NEW.value());
        UUID id = createFundedAccount(transaction);
        UUID otherId = createFundedAccount(transaction);
        transaction.executeWithoutResult(status -> {
            var loaded = accounts.findById(id).orElseThrow();
            var other = accounts.findById(otherId).orElseThrow();
            loaded.reserve(BigDecimal.ONE);
            other.reserve(BigDecimal.ONE);
            independent.executeWithoutResult(concurrent ->
                    accounts.findById(id).orElseThrow().reserve(BigDecimal.TEN));

            assertThatThrownBy(() -> fundingSources.findByIdForUpdate(id))
                    .isInstanceOf(InvalidDataAccessApiUsageException.class)
                    .rootCause().isInstanceOf(IllegalStateException.class)
                    .hasMessage("Funding source must be locked before loading it");
            assertThat(entityManager.contains(loaded)).isTrue();
            assertThat(entityManager.contains(other)).isTrue();
            assertThat(loaded.getReservedAmount()).isEqualByComparingTo("1");
            assertThat(other.getReservedAmount()).isEqualByComparingTo("1");
            status.setRollbackOnly();
        });
        assertThat(accounts.findById(id).orElseThrow().getReservedAmount()).isEqualByComparingTo("10");
        assertThat(accounts.findById(otherId).orElseThrow().getReservedAmount()).isZero();
    }

    @Test
    void rollsBackAFlushedReservationAndReleasesTheLock() {
        var transaction = new TransactionTemplate(transactionManager);
        UUID id = createFundedAccount(transaction);
        transaction.executeWithoutResult(status -> {
            fundingSources.findByIdForUpdate(id).orElseThrow().reserve(BigDecimal.TEN);
            var probe = new TransactionTemplate(transactionManager);
            probe.setPropagationBehavior(Propagation.REQUIRES_NEW.value());
            assertThatThrownBy(() -> probe.executeWithoutResult(other -> {
                jdbc.execute("SET LOCAL lock_timeout = '250ms'");
                jdbc.update("UPDATE funding_sources SET version = version WHERE id = ?", id);
            })).rootCause().isInstanceOfSatisfying(PSQLException.class,
                    failure -> assertThat(failure.getSQLState()).isEqualTo("55P03"));
            entityManager.flush();
            status.setRollbackOnly();
        });
        transaction.executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL lock_timeout = '2s'");
            assertThat(fundingSources.findByIdForUpdate(id).orElseThrow().getReservedAmount()).isZero();
        });
    }

    @Test
    void doesNotReuseANumberAfterTheGeneratingTransactionRollsBack() {
        var transaction = new TransactionTemplate(transactionManager);
        String abandoned = transaction.execute(status -> {
            String generated = numbers.nextAccountNumber();
            status.setRollbackOnly();
            return generated;
        });
        assertThat(numbers.nextAccountNumber()).isGreaterThan(abandoned);
    }

    @Test
    void rejectsAnUpdateFromAnObsoleteBankAccountVersion() {
        var transaction = new TransactionTemplate(transactionManager);
        var independent = new TransactionTemplate(transactionManager);
        independent.setPropagationBehavior(Propagation.REQUIRES_NEW.value());
        UUID id = createFundedAccount(transaction);
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            var stale = accounts.findById(id).orElseThrow();
            independent.executeWithoutResult(other -> accounts.findById(id).orElseThrow().reserve(BigDecimal.TEN));
            stale.reserve(BigDecimal.ONE);
        })).isInstanceOf(OptimisticLockingFailureException.class);
        assertThat(accounts.findById(id).orElseThrow().getReservedAmount()).isEqualByComparingTo("10");
    }

    private UUID createFundedAccount(TransactionTemplate transaction) {
        return transaction.execute(status -> {
            var account = new BankAccount(UUID.randomUUID(), numbers.nextAccountNumber(), UUID.randomUUID(), NOW);
            account.credit(new BigDecimal("1000"));
            return accounts.save(account).getId();
        });
    }

    private String awaitBlockedSql(int blockerPid, int blockedPid) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            var sql = jdbc.queryForList("""
                    SELECT query FROM pg_stat_activity WHERE pid = ? AND ? = ANY(pg_blocking_pids(pid))
                    """, String.class, blockedPid, blockerPid);
            // The activity string can still reflect the connection's preceding isolation probe.
            if (!sql.isEmpty() && !"SHOW TRANSACTION ISOLATION LEVEL".equalsIgnoreCase(sql.getFirst())) {
                return sql.getFirst();
            }
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("PostgreSQL did not report the second transaction blocked by the first");
    }

    private static void awaitBankAccountLatch(CountDownLatch latch) {
        try {
            assertThat(latch.await(12, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    private UUID insertAccountFundingSource() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO funding_sources (id, holder_id, booked_balance, reserved_amount, currency, status, version)
                VALUES (?, ?, 0, 0, 'MAD', 'ACTIVE', 0)
                """, id, UUID.randomUUID());
        return id;
    }

    private void assertBankAccountSqlFailure(Runnable statement, String sqlState, String constraint) {
        assertThatThrownBy(statement::run)
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause().isInstanceOfSatisfying(PSQLException.class, failure -> {
                    assertThat(failure.getSQLState()).isEqualTo(sqlState);
                    assertThat(failure.getServerErrorMessage().getConstraint()).isEqualTo(constraint);
                });
    }

    @Test
    @Transactional
    void fundingSourceLookupsExecuteOnPostgresForAnUnknownId() {
        UUID id = UUID.randomUUID();
        assertThat(fundingSources.findById(id)).isEmpty();
        assertThat(fundingSources.findByIdForUpdate(id)).isEmpty();
    }

    @Test
    void fundingSourceMigrationGrantsOnlyRequiredTablePermissions() {
        var privileges = jdbc.queryForList("""
                SELECT privilege_type FROM information_schema.table_privileges
                WHERE table_schema = 'public' AND table_name = 'funding_sources'
                  AND grantee = current_user AND is_grantable = 'NO'
                """, String.class);
        assertThat(privileges).containsExactlyInAnyOrder("SELECT", "INSERT", "UPDATE");
        assertThat(jdbc.queryForObject("""
                SELECT has_table_privilege(current_user, 'public.funding_sources', 'DELETE')
                    OR has_table_privilege(current_user, 'public.funding_sources', 'TRUNCATE')
                """, Boolean.class)).isFalse();
    }

    @Test
    void fundingSourceMigrationEnforcesBalancesAndStatus() {
        UUID id = UUID.randomUUID();
        assertThat(jdbc.update("""
                INSERT INTO funding_sources (id, holder_id, booked_balance, reserved_amount, currency, status, version)
                VALUES (?, ?, 92233720368547758.07, 0, 'MAD', 'ACTIVE', 0)
                """, id, UUID.randomUUID())).isEqualTo(1);

        assertFundingConstraint(id, "booked_balance = -0.01", "ck_funding_sources_booked_balance");
        assertFundingConstraint(id, "booked_balance = 92233720368547758.08", "ck_funding_sources_booked_balance");
        assertFundingConstraint(id, "reserved_amount = -0.01", "ck_funding_sources_reserved_amount");
        assertFundingConstraint(id, "reserved_amount = 92233720368547758.08", "ck_funding_sources_reserved_amount");
        assertFundingConstraint(id, "currency = 'EUR'", "ck_funding_sources_currency");
        assertFundingConstraint(id, "status = 'UNKNOWN'", "ck_funding_sources_status");
        assertFundingConstraint(id, "status = 'CLOSED'", "ck_funding_sources_closed_balances");
        assertThat(jdbc.update("""
                UPDATE funding_sources SET booked_balance = 0, status = 'CLOSED', version = 1 WHERE id = ?
                """, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM funding_sources WHERE id = ?", String.class, id))
                .isEqualTo("CLOSED");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM funding_sources WHERE id = ?", id))
                .rootCause().isInstanceOfSatisfying(PSQLException.class,
                        failure -> assertThat(failure.getSQLState()).isEqualTo("42501"));
    }

    private void assertFundingConstraint(UUID id, String assignment, String constraint) {
        assertThatThrownBy(() -> jdbc.update("UPDATE funding_sources SET " + assignment + " WHERE id = ?", id))
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause().isInstanceOfSatisfying(PSQLException.class, failure -> {
                    assertThat(failure.getSQLState()).isEqualTo("23514");
                    assertThat(failure.getServerErrorMessage().getConstraint()).isEqualTo(constraint);
                });
    }

    @Test
    void reportsTheLosingConcurrentInsertAfterRollback() throws Exception {
        verifyConcurrentDecisions(UUID.randomUUID(), DataIntegrityViolationException.class, 0L);
    }

    @Test
    void reportsTheLosingConcurrentUpdateAfterRollback() throws Exception {
        UUID client = UUID.randomUUID();
        repository.saveAndFlush(new IdentityVerification(client));

        verifyConcurrentDecisions(client, OptimisticLockingFailureException.class, 1L);
    }

    @Test
    void replaysApprovalWithoutRepeatingTheTransition() {
        UUID client = UUID.randomUUID();
        var service = service(client, UUID.randomUUID());
        var first = service.decide(client, VERIFIED, KEY);
        var version = repository.findByClientId(client).orElseThrow().getVersion();

        assertThat(service.decide(client, VERIFIED, KEY)).isEqualTo(first);
        assertThat(repository.findByClientId(client).orElseThrow().getVersion()).isEqualTo(version);
    }

    @Test
    void replaysTheInitialResultAfterTheCurrentStatusChanges() {
        UUID client = UUID.randomUUID();
        var service = service(client, UUID.randomUUID());
        var initial = service.decide(client, REJECTED, KEY);
        service.decide(client, VERIFIED, "identity-new-intent");

        var replay = service.decide(client, REJECTED, KEY);
        assertThat(replay).isEqualTo(initial);
        assertThat(IdentityMapper.toResponse(replay)).isEqualTo(new IdentityResponse(client, REJECTED));
        assertThat(service.consult(client).status()).isEqualTo(VERIFIED);
    }

    @Test
    void rollsBackBothDecisionAndRecordWhenTheTransactionFailsAfterFlushing() {
        UUID client = UUID.randomUUID();
        UUID agent = UUID.randomUUID();
        Request request = new Request(agent.toString(), "IDENTITY_VERIFICATION_DECISION", client.toString(),
                KEY, "status=VERIFIED", NOW);
        IllegalStateException failure = new IllegalStateException("Failure after both inserts are flushed");

        assertThatThrownBy(() -> idempotency.execute(request, () -> {
            writer.record(client, VERIFIED, agent, NOW);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void beforeCommit(boolean readOnly) {
                    throw failure;
                }
            });
            return new Response(200, VERIFIED.name());
        })).isSameAs(failure);

        assertThat(repository.findByClientId(client)).isEmpty();
        assertThat(idempotency.replay(request)).isEmpty();
        assertThat(service(client, agent).decide(client, VERIFIED, KEY).status()).isEqualTo(VERIFIED);
    }

    @Test
    void concurrentSameKeyAndPayloadBothReturnTheInitialDecision() throws Exception {
        UUID client = UUID.randomUUID();
        var service = service(client, UUID.randomUUID());
        reads.arm(client);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> service.decide(client, VERIFIED, KEY));
            var second = workers.submit(() -> service.decide(client, VERIFIED, KEY));

            assertThat(first.get(20, TimeUnit.SECONDS)).isEqualTo(second.get(20, TimeUnit.SECONDS));
        }
        assertThat(repository.findByClientId(client).orElseThrow().getVersion()).isZero();
    }

    @Test
    void concurrentSameKeyAndDifferentPayloadReturnAnIdempotencyConflict() throws Exception {
        UUID client = UUID.randomUUID();
        var service = service(client, UUID.randomUUID());
        reads.arm(client);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var approval = workers.submit(() -> decide(service, client, VERIFIED));
            var rejection = workers.submit(() -> decide(service, client, REJECTED));

            assertThat(new Object[] {approval.get(20, TimeUnit.SECONDS), rejection.get(20, TimeUnit.SECONDS)})
                    .satisfiesExactlyInAnyOrder(
                            outcome -> assertThat(outcome).isInstanceOf(IdentityVerificationService.Result.class),
                            outcome -> assertThat(outcome).isInstanceOf(IdempotencyConflictException.class));
        }
        assertThat(repository.findByClientId(client).orElseThrow().getVersion()).isZero();
    }

    @Test
    void concurrentRecordInsertsReplayTheWinnerWithoutLoggingTheKey(CapturedOutput output) throws Exception {
        String key = "sensitive-postgres-log-marker";
        Request request = new Request(UUID.randomUUID().toString(), "TEST", UUID.randomUUID().toString(),
                key, "same-request", NOW);
        var bothExecuted = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> idempotency.execute(request, () -> {
                await(bothExecuted);
                return new Response(200, "first");
            }));
            var second = workers.submit(() -> idempotency.execute(request, () -> {
                await(bothExecuted);
                return new Response(200, "second");
            }));

            assertThat(first.get(20, TimeUnit.SECONDS)).isEqualTo(second.get(20, TimeUnit.SECONDS));
            assertThat(idempotency.replay(request)).contains(first.get());
        }
        assertThat(output.getAll()).contains("constraint=IDEMPOTENCY_SCOPE, SQLState=23505")
                .doesNotContain(key, request.actorId(), request.resourceKey(), "duplicate key value");
    }

    private void verifyConcurrentDecisions(UUID client, Class<? extends Throwable> cause, long version)
            throws Exception {
        UUID approvingAgent = UUID.randomUUID();
        UUID rejectingAgent = UUID.randomUUID();
        IdentityVerificationService approver = service(client, approvingAgent);
        IdentityVerificationService rejecter = service(client, rejectingAgent);

        reads.arm(client);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var approval = workers.submit(() -> decide(approver, client, VERIFIED));
            var rejection = workers.submit(() -> decide(rejecter, client, REJECTED));

            assertThat(new Object[] {approval.get(20, TimeUnit.SECONDS), rejection.get(20, TimeUnit.SECONDS)})
                    .satisfiesExactlyInAnyOrder(
                            outcome -> assertThat(outcome).isInstanceOf(IdentityVerificationService.Result.class),
                            outcome -> assertThat(outcome).isInstanceOfSatisfying(DecisionConflictException.class,
                                    error -> assertThat(error).hasCauseInstanceOf(cause)));
        }

        var persisted = repository.findByClientId(client).orElseThrow();
        assertThat(persisted.getVersion()).isEqualTo(version);
        assertThat(persisted.getDecidedAt()).isEqualTo(NOW);
        assertThat(persisted.getVerifiedBy())
                .isEqualTo(persisted.isVerified() ? approvingAgent : rejectingAgent);
    }

    private IdentityVerificationService service(UUID client, UUID agent) {
        var authentication = mock(AuthenticatedIdentityContext.class);
        when(authentication.currentActor()).thenReturn(Optional.of(new Actor(agent, "AGENT")));
        var users = mock(IdentityUserDirectory.class);
        when(users.findRoleById(client)).thenReturn(Optional.of("CLIENT"));
        return new IdentityVerificationService(authentication, users, repository, writer,
                idempotency, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static Object decide(IdentityVerificationService service, UUID client, IdentityStatus decision) {
        try {
            return service.decide(client, decision, KEY);
        } catch (DecisionConflictException | IdempotencyConflictException conflict) {
            return conflict;
        }
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Concurrent PostgreSQL test interrupted", interrupted);
        } catch (BrokenBarrierException | TimeoutException failure) {
            throw new IllegalStateException("Both PostgreSQL transactions must reach the barrier", failure);
        }
    }

    static class ConcurrentReads {
        private volatile UUID client;
        private final CyclicBarrier barrier = new CyclicBarrier(2);

        void arm(UUID clientId) {
            client = clientId;
        }

        void synchronize(UUID clientId) {
            if (clientId.equals(client)) {
                await(barrier);
            }
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ConcurrentReadsConfiguration {

        @Bean
        com.fasterxml.jackson.databind.ObjectMapper oppositionSnapshotMapper() {
            return new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
        }

        @Bean
        ConcurrentReads concurrentReads() {
            return new ConcurrentReads();
        }

        @Bean
        IdentityVerificationDecisionWriter decisionWriter(IdentityVerificationRepository repository,
                ConcurrentReads reads) {
            IdentityVerificationRepository coordinated = mock(
                    IdentityVerificationRepository.class, AdditionalAnswers.delegatesTo(repository));
            doAnswer(invocation -> {
                UUID client = invocation.getArgument(0);
                Optional<IdentityVerification> result = repository.findByClientId(client);
                reads.synchronize(client);
                return result;
            }).when(coordinated).findByClientId(any());
            return new IdentityVerificationDecisionWriter(coordinated);
        }
    }
}
