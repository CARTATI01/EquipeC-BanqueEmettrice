package ma.cartati.issuer.card.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

@EnabledIfSystemProperty(named = "cfl33.postgres.tests", matches = "true")
class PanRotationPostgresTests {

    @Test
    void closesDrainsAndCutsOverOnlyAfterCompleteCoverageAndIncidentAcknowledgement() throws Exception {
        try (var postgres = new PostgreSQLContainer<>("postgres:16")) {
            postgres.start();
            var admin = new JdbcTemplate(source(postgres, postgres.getUsername(), postgres.getPassword()));
            String password = UUID.randomUUID().toString();
            for (String role : new String[]{"issuer_core_app", "pan_transition_test", "pan_worker_test"}) {
                admin.execute("CREATE ROLE " + role + " LOGIN PASSWORD '" + password + "'");
            }
            Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                    .locations("classpath:db/migration", "classpath:db/postgresql").load().migrate();
            admin.execute("""
                    GRANT EXECUTE ON FUNCTION public.pan_set_issuance(uuid, boolean),
                        public.pan_transition_hmac(uuid, uuid, uuid, uuid),
                        public.pan_clear_rotation_incident(uuid, uuid) TO pan_transition_test
                    """);
            admin.execute("""
                    GRANT EXECUTE ON FUNCTION public.pan_report_rotation_incident(uuid, uuid),
                        public.pan_lock_backfill(uuid) TO pan_worker_test
                    """);
            var appSource = source(postgres, "issuer_core_app", password);
            var app = new JdbcTemplate(appSource);
            var tx = new TransactionTemplate(new DataSourceTransactionManager(appSource));
            var operatorSource = source(postgres, "pan_transition_test", password);
            var operator = new JdbcTemplate(operatorSource);
            var workerSource = source(postgres, "pan_worker_test", password);
            var worker = new JdbcTemplate(workerSource);
            UUID aes = register(admin, "aes");
            UUID old = register(admin, "hmac");
            UUID next = register(admin, "hmac");
            UUID single = UUID.randomUUID();
            admin.update("INSERT INTO pan_crypto_policy VALUES (TRUE, ?, ?, ?, NULL)", single, aes, old);
            UUID expired = UUID.randomUUID();
            UUID closed = UUID.randomUUID();
            assertSqlState(() -> insertCard(app, expired), "55000");
            assertSqlState(() -> app.queryForList("SELECT pan_set_issuance(?, TRUE)", single), "42501");
            assertSqlState(() -> worker.queryForList("SELECT pan_set_issuance(?, TRUE)", single), "42501");
            assertSqlState(() -> operator.queryForList("SELECT * FROM card_pan_protections"), "42501");
            assertSqlState(() -> worker.update("DELETE FROM card_pan_fingerprints"), "42501");
            assertSqlState(() -> worker.queryForList("SELECT * FROM card_pan_protections"), "42501");
            assertSqlState(() -> operator.update("UPDATE pan_crypto_policy SET generation = ?", UUID.randomUUID()), "42501");
            gate(operator, single, true);

            assertSqlState(() -> tx.executeWithoutResult(status -> insertCard(app, expired)), "23514");
            createProtectedCard(tx, app, expired, aes, old, null, (byte) 1);
            createProtectedCard(tx, app, closed, aes, old, null, (byte) 2);
            admin.update("UPDATE cards SET status = 'EXPIRED' WHERE id = ?", expired);
            new TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                    java.util.Objects.requireNonNull(admin.getDataSource()))).executeWithoutResult(status -> {
                admin.update("UPDATE cards SET status = 'CLOSED' WHERE id = ?", closed);
                admin.update("""
                        UPDATE funding_sources SET status = 'CLOSED'
                        WHERE id = (SELECT prepaid_balance_id FROM cards WHERE id = ?)
                        """, closed);
                admin.update("INSERT INTO card_closures VALUES (?, ?, 'BANK_INITIATIVE', now())", closed, UUID.randomUUID());
            });

            var held = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
                var issuance = threads.submit(() -> tx.executeWithoutResult(status -> {
                    app.queryForList("SELECT require_open_pan_issuance(?)", single);
                    held.countDown();
                    await(release);
                    createProtectedCard(tx, app, UUID.randomUUID(), aes, old, null, (byte) 3);
                }));
                assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();
                try {
                    var suspension = new TransactionTemplate(new DataSourceTransactionManager(operatorSource));
                    assertSqlState(() -> suspension.executeWithoutResult(status -> {
                        operator.execute("SET LOCAL lock_timeout = '250ms'");
                        gate(operator, single, false);
                    }), "55P03");
                } finally {
                    release.countDown();
                }
                issuance.get(10, TimeUnit.SECONDS);
            }
            gate(operator, single, false);
            assertThat(app.queryForObject("SELECT find_card_id_by_pan_fingerprint(?, ?)",
                    UUID.class, old, digest((byte) 1))).isEqualTo(expired);
            assertSqlState(() -> insertCard(app, UUID.randomUUID()), "55000");
            UUID dual = UUID.randomUUID();
            operator.queryForList("SELECT pan_transition_hmac(?, ?, ?, ?)", single, dual, old, next);
            assertSqlState(() -> gate(operator, single, true), "55000");
            assertSqlState(() -> app.queryForList("SELECT require_open_pan_issuance(?)", single), "55000");
            assertThat(worker.queryForObject("SELECT pan_lock_backfill(?)", UUID.class, dual)).isEqualTo(next);
            gate(operator, dual, true);

            assertSqlState(() -> createProtectedCard(tx, app, UUID.randomUUID(), aes, old, null, (byte) 4), "23514");
            createProtectedCard(tx, app, UUID.randomUUID(), aes, old, next, (byte) 4);
            gate(operator, dual, false);
            UUID finalGeneration = UUID.randomUUID();
            assertSqlState(() -> cutover(operator, dual, finalGeneration, next), "55000");
            assertSqlState(() -> admin.update("""
                    UPDATE pan_crypto_policy SET generation = ?, hmac_primary_id = ?, hmac_secondary_id = NULL
                    WHERE singleton
                    """, finalGeneration, next), "55000");
            assertThat(admin.queryForObject("SELECT generation FROM pan_crypto_policy", UUID.class)).isEqualTo(dual);

            var workerTransaction = new TransactionTemplate(new DataSourceTransactionManager(workerSource));
            workerTransaction.executeWithoutResult(status -> {
                worker.queryForObject("SELECT pan_lock_backfill(?)", UUID.class, dual);
                status.setRollbackOnly();
            });
            UUID incident = UUID.randomUUID();
            worker.queryForList("SELECT pan_report_rotation_incident(?, ?)", dual, incident);
            assertThat(admin.queryForObject("SELECT blocking_incident FROM pan_rotation_state", UUID.class)).isEqualTo(incident);
            assertSqlState(() -> worker.queryForObject("SELECT pan_lock_backfill(?)", UUID.class, dual), "55000");
            assertSqlState(() -> cutover(operator, dual, finalGeneration, next), "55000");
            assertSqlState(() -> gate(operator, dual, true), "55000");
            assertSqlState(() -> worker.queryForList("SELECT pan_clear_rotation_incident(?, ?)", dual, incident), "42501");
            assertSqlState(() -> operator.queryForList("SELECT pan_clear_rotation_incident(?, ?)", dual, UUID.randomUUID()), "55000");
            operator.queryForList("SELECT pan_clear_rotation_incident(?, ?)", dual, incident);

            gate(operator, dual, true);
            alias(app, expired, next, (byte) 1);
            assertSqlState(() -> alias(app, expired, UUID.randomUUID(), (byte) 11), "55000");
            UUID drained = admin.queryForObject("""
                    SELECT c.id FROM cards c JOIN card_pan_fingerprints f ON f.card_id = c.id
                    WHERE f.hmac_key_version = ? AND f.fingerprint = ?
                    """, UUID.class, old.toString(), digest((byte) 3));
            alias(app, drained, next, (byte) 3);
            gate(operator, dual, false);
            assertSqlState(() -> cutover(operator, dual, finalGeneration, next), "55000");
            gate(operator, dual, true);
            alias(app, closed, next, (byte) 2);
            gate(operator, dual, false);
            cutover(operator, dual, finalGeneration, next);
            assertThat(admin.queryForObject("SELECT generation FROM pan_crypto_policy", UUID.class)).isEqualTo(finalGeneration);
            assertSqlState(() -> app.queryForList("SELECT require_open_pan_issuance(?)", dual), "55000");
            gate(operator, finalGeneration, true);
            assertThat(app.queryForObject("SELECT find_card_id_by_pan_fingerprint(?, ?)",
                    UUID.class, next, digest((byte) 2))).isEqualTo(closed);
            assertThat(admin.queryForObject("SELECT count(*) FROM card_pan_fingerprints WHERE hmac_key_version = ?",
                    Integer.class, old.toString())).isEqualTo(4);
        }
    }

    private static void insertCard(JdbcTemplate jdbc, UUID card) {
        UUID holder = UUID.randomUUID();
        UUID funding = UUID.randomUUID();
        jdbc.update("INSERT INTO funding_sources VALUES (?, ?, 0, 0, 'MAD', 'ACTIVE', 0)", funding, holder);
        jdbc.update("INSERT INTO prepaid_balances VALUES (?)", funding);
        jdbc.update("""
                INSERT INTO cards (id, card_reference, holder_id, last4, issued_at, expiration_date,
                    card_type, status, policy_id, policy_scope, prepaid_balance_id, identification_level, version)
                SELECT ?, ?, ?, '9999', now(), CURRENT_DATE + 1,
                    'PREPAID', 'ACTIVE', id, policy_scope, ?, 'ANONYMOUS', 0
                FROM card_limit_policies WHERE policy_scope = 'PREPAID_ANONYMOUS' AND revision = 1
                """, card, UUID.randomUUID(), holder, funding);
    }

    private static void createProtectedCard(TransactionTemplate tx, JdbcTemplate app, UUID card,
            UUID aes, UUID primary, UUID secondary, byte marker) {
        tx.executeWithoutResult(status -> {
            insertCard(app, card);
            app.update("INSERT INTO card_pan_protections VALUES (?, 1, ?, ?, ?)",
                    card, aes.toString(), new byte[12], new byte[32]);
            alias(app, card, primary, marker);
            if (secondary != null) {
                alias(app, card, secondary, marker);
            }
        });
    }

    private static void alias(JdbcTemplate app, UUID card, UUID version, byte marker) {
        app.update("INSERT INTO card_pan_fingerprints VALUES (?, ?, ?, ?)",
                UUID.randomUUID(), card, version.toString(), digest(marker));
    }

    private static byte[] digest(byte marker) {
        byte[] result = new byte[32];
        result[0] = marker;
        return result;
    }

    private static UUID register(JdbcTemplate jdbc, String usage) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO pan_key_bindings VALUES (?, 'test-local', ?, ?)", id, usage, new byte[32]);
        return id;
    }

    private static void gate(JdbcTemplate jdbc, UUID generation, boolean open) {
        jdbc.queryForList("SELECT pan_set_issuance(?, ?)", generation, open);
    }

    private static void cutover(JdbcTemplate jdbc, UUID current, UUID next, UUID key) {
        jdbc.queryForList("SELECT pan_transition_hmac(?, ?, ?, NULL)", current, next, key);
    }

    private static DriverManagerDataSource source(PostgreSQLContainer<?> database, String user, String password) {
        return new DriverManagerDataSource(database.getJdbcUrl(), user, password);
    }

    private static void assertSqlState(Runnable action, String sqlState) {
        assertThatThrownBy(action::run).rootCause().isInstanceOfSatisfying(SQLException.class,
                failure -> assertThat(failure.getSQLState()).isEqualTo(sqlState));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(failure);
        }
    }
}
