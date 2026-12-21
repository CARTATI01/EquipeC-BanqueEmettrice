package ma.cartati.issuer.identity.service;

import static ma.cartati.issuer.identity.enums.IdentityStatus.REJECTED;
import static ma.cartati.issuer.identity.enums.IdentityStatus.VERIFIED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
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
import ma.cartati.issuer.account.entity.BankAccount;
import ma.cartati.issuer.account.repository.BankAccountNumberGenerator;
import ma.cartati.issuer.account.repository.BankAccountRepository;
import ma.cartati.issuer.audit.enums.AuditAction;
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
        AuditEventWriter.class, AuditEventReader.class, AuditEventRepository.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@ExtendWith(OutputCaptureExtension.class)
class IdentityVerificationPostgresTests {

    private static final Instant NOW = Instant.parse("2026-12-20T12:00:00Z");
    private static final String KEY = "identity-test-key";
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16")
            .withDatabaseName("issuer_core")
            .withPassword(UUID.randomUUID().toString())
            .withTmpFs(Map.of("/var/lib/postgresql/data", "rw"))
            .withReuse(false);
    private static final String APP_PASSWORD = UUID.randomUUID().toString();
    private static final String FLYWAY_PASSWORD = UUID.randomUUID().toString();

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

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) throws SQLException {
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
    }

    @AfterAll
    static void stopPostgres() {
        POSTGRES.stop();
    }

    @Test
    void rollsBackSuccessWithTheBusinessMutationAndRecordsTheFailureAfterwards() {
        var transaction = new TransactionTemplate(transactionManager);
        UUID id = createFundedAccount(transaction);
        UUID agent = UUID.randomUUID();
        asAuditActor(agent, "AGENT", () -> {
            assertThatThrownBy(() -> auditWriter.recordSuccess(AuditAction.ACCOUNT_BLOCKING, id, null))
                    .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
            transaction.executeWithoutResult(status -> {
                accounts.findById(id).orElseThrow().block();
                auditWriter.recordSuccess(AuditAction.ACCOUNT_BLOCKING, id, null);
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
                            auditWriter.recordSuccess(AuditAction.ACCOUNT_BLOCKING, id, null);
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
            if (!sql.isEmpty()) {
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
