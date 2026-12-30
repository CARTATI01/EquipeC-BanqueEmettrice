package ma.cartati.issuer.payment.repository;

import static org.assertj.core.api.Assertions.*;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.payment.entity.PaymentTransaction;
import ma.cartati.issuer.payment.entity.OtpChallenge;
import ma.cartati.issuer.payment.entity.Reversal;
import ma.cartati.issuer.payment.enums.OtpChallengeStatus;
import ma.cartati.issuer.payment.enums.PaymentChannel;
import ma.cartati.issuer.payment.enums.PaymentDecisionReason;
import ma.cartati.issuer.payment.enums.PaymentStatus;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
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
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PaymentTransactionPostgresTests {
    private static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16")
            .withDatabaseName("issuer_core").withPassword(UUID.randomUUID().toString()).withReuse(false);
    private static final String APP = UUID.randomUUID().toString();
    private static final String OWNER = UUID.randomUUID().toString();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) throws SQLException {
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
