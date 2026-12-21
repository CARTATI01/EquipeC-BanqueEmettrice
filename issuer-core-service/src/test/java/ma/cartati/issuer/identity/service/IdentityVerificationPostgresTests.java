package ma.cartati.issuer.identity.service;

import static ma.cartati.issuer.identity.enums.IdentityStatus.REJECTED;
import static ma.cartati.issuer.identity.enums.IdentityStatus.VERIFIED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.PostgreSQLContainer;

@EnabledIfSystemProperty(named = "cfl33.postgres.tests", matches = "true")
@DataJpaTest(properties = "logging.level.ma.cartati.issuer.common.UniqueConstraint=DEBUG")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Import({IdentityVerificationPostgresTests.ConcurrentReadsConfiguration.class, IdempotencyService.class})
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
