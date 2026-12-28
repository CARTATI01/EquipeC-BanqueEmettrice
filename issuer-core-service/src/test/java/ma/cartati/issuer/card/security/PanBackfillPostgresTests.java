package ma.cartati.issuer.card.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.spec.SecretKeySpec;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

@EnabledIfSystemProperty(named = "cfl33.postgres.tests", matches = "true")
@ExtendWith(OutputCaptureExtension.class)
class PanBackfillPostgresTests {

    private static final String ENVIRONMENT = "backfill-test";

    @TempDir
    Path keys;

    @Test
    void resumesAReservedBatchFailsClosedAndCompletesTheRotation(CapturedOutput output) throws Exception {
        try (var database = new PostgreSQLContainer<>("postgres:16")) {
            database.start();
            var admin = new JdbcTemplate(source(database, database.getUsername(), database.getPassword()));
            String password = UUID.randomUUID().toString();
            for (String role : List.of("issuer_core_app", "pan_backfill_test", "pan_transition_test")) {
                admin.execute("CREATE ROLE " + role + " LOGIN PASSWORD '" + password + "'");
            }
            Flyway.configure().dataSource(database.getJdbcUrl(), database.getUsername(), database.getPassword())
                    .locations("classpath:db/migration", "classpath:db/postgresql").load().migrate();
            admin.execute("""
                    GRANT EXECUTE ON FUNCTION public.pan_reserve_backfill_batch(uuid,uuid,integer),
                        public.pan_load_backfill_batch(uuid,uuid),
                        public.pan_insert_backfill_alias(uuid,uuid,uuid,uuid,bytea),
                        public.pan_complete_backfill_batch(uuid,uuid), public.pan_fail_backfill_batch(uuid,uuid),
                        public.matches_pan_key_binding(uuid,text,text,bytea) TO pan_backfill_test
                    """);
            admin.execute("""
                    GRANT EXECUTE ON FUNCTION public.pan_set_issuance(uuid,boolean),
                        public.pan_transition_hmac(uuid,uuid,uuid,uuid),
                        public.pan_clear_rotation_incident(uuid,uuid) TO pan_transition_test
                    """);
            var workerSource = source(database, "pan_backfill_test", password);
            var workerSql = new JdbcTemplate(workerSource);
            var app = new JdbcTemplate(source(database, "issuer_core_app", password));
            var operator = new JdbcTemplate(source(database, "pan_transition_test", password));

            UUID historicalAes = register(admin, "aes", (byte) 1);
            UUID currentAes = register(admin, "aes", (byte) 2);
            UUID primary = register(admin, "hmac", (byte) 3);
            UUID secondary = register(admin, "hmac", (byte) 4);
            UUID initial = UUID.randomUUID();
            UUID transitioned = UUID.randomUUID();
            UUID dual = UUID.randomUUID();
            UUID completed = UUID.randomUUID();
            admin.update("INSERT INTO pan_crypto_policy VALUES (TRUE, ?, ?, ?, NULL)", initial, historicalAes, primary);
            operator.queryForList("SELECT pan_set_issuance(?, TRUE)", initial);
            var nonces = new AtomicInteger();
            var crypto = new PanProtection(ignored -> ByteBuffer.allocate(12).putInt(nonces.incrementAndGet()).array());
            var seedTransaction = new TransactionTemplate(new DataSourceTransactionManager(admin.getDataSource()));
            var first = seed(seedTransaction, admin, crypto, 1, "CLASSIC", "EXPIRED", historicalAes, primary);
            var second = seed(seedTransaction, admin, crypto, 2, "PREPAID", "CLOSED", historicalAes, primary);
            var third = seed(seedTransaction, admin, crypto, 3, "VIRTUAL", "BLOCKED", historicalAes, primary);
            operator.queryForList("SELECT pan_set_issuance(?, FALSE)", initial);
            admin.update("UPDATE pan_crypto_policy SET aes_key_id = ?, generation = ? WHERE singleton",
                    currentAes, transitioned);
            operator.queryForList("SELECT pan_transition_hmac(?, ?, ?, ?)", transitioned, dual, primary, secondary);

            var signer = PanManifestFixture.signer();
            PanManifestFixture.manifest(keys, signer, ENVIRONMENT, dual,
                    PanManifestFixture.line(ENVIRONMENT, "aes", historicalAes, (byte) 1)
                            + PanManifestFixture.line(ENVIRONMENT, "aes", currentAes, (byte) 2)
                            + PanManifestFixture.line(ENVIRONMENT, "hmac", primary, (byte) 3)
                            + PanManifestFixture.line(ENVIRONMENT, "hmac", secondary, (byte) 4));
            PanManifestFixture.key(keys, "aes", historicalAes, (byte) 1);
            PanManifestFixture.key(keys, "hmac", primary, (byte) 3);
            PanManifestFixture.key(keys, "hmac", secondary, (byte) 4);
            var worker = new PanBackfillWorker(workerSource, keys, PanManifestFixture.trust(signer), ENVIRONMENT, dual, 2);

            assertSqlState(() -> app.queryForList("SELECT pan_reserve_backfill_batch(?, ?, 2)", dual, UUID.randomUUID()), "42501");
            assertSqlState(() -> app.queryForList("SELECT * FROM card_pan_protections"), "42501");
            assertSqlState(() -> workerSql.queryForList("SELECT * FROM card_pan_protections"), "42501");
            assertSqlState(() -> workerSql.update("UPDATE card_pan_protections SET nonce = nonce"), "42501");
            assertSqlState(() -> workerSql.update("DELETE FROM card_pan_fingerprints"), "42501");
            assertSqlState(() -> workerSql.queryForList("SELECT pan_clear_rotation_incident(?, ?)", dual, UUID.randomUUID()), "42501");
            assertSqlState(() -> workerSql.queryForList("SELECT pan_reserve_backfill_batch(?, ?, 2)", initial, UUID.randomUUID()), "55000");
            var workerTransaction = new TransactionTemplate(new DataSourceTransactionManager(workerSource));
            assertSqlState(() -> workerTransaction.executeWithoutResult(status -> {
                UUID sameTransaction = reserve(workerSql, dual);
                workerSql.queryForList("SELECT * FROM pan_load_backfill_batch(?, ?)", dual, sameTransaction);
            }), "55000");

            UUID reserved;
            try (var abandoned = workerSource.getConnection();
                 var lock = abandoned.createStatement();
                 var claim = abandoned.prepareStatement("SELECT pan_reserve_backfill_batch(?, ?, 2)")) {
                lock.execute("SELECT pg_advisory_lock(62428, 1)");
                claim.setObject(1, dual);
                claim.setObject(2, UUID.randomUUID());
                try (var rows = claim.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    reserved = rows.getObject(1, UUID.class);
                }
                assertThat(worker.runOneBatch().status()).isEqualTo(PanBackfillWorker.Status.BUSY);
            }
            assertThat(reserve(workerSql, dual)).isEqualTo(reserved);
            assertSqlState(() -> operator.queryForList("SELECT pan_set_issuance(?, TRUE)", dual), "55000");
            assertSqlState(() -> cutover(operator, dual, completed, secondary), "55000");
            assertSqlState(() -> workerSql.queryForList("SELECT pan_insert_backfill_alias(?, ?, ?, ?, ?)",
                    dual, reserved, first.card(), UUID.randomUUID(), fingerprint(first.pan(), (byte) 4)), "55000");
            assertThat(aliasCount(admin, secondary)).isZero();

            admin.update("UPDATE card_pan_fingerprints SET fingerprint = ? WHERE card_id = ? AND hmac_key_version = ?",
                    new byte[32], second.card(), primary.toString());
            assertIncident(worker, admin, operator, dual, completed, secondary);
            assertThat(aliasCount(admin, secondary)).isZero();
            admin.update("UPDATE card_pan_fingerprints SET fingerprint = ? WHERE card_id = ? AND hmac_key_version = ?",
                    second.primary(), second.card(), primary.toString());

            byte[] altered = second.protection().ciphertextAndTag();
            altered[0] ^= 1;
            admin.update("UPDATE card_pan_protections SET ciphertext_and_tag = ? WHERE card_id = ?", altered, second.card());
            assertIncident(worker, admin, operator, dual, completed, secondary);
            assertThat(aliasCount(admin, secondary)).isZero();
            admin.update("UPDATE card_pan_protections SET ciphertext_and_tag = ? WHERE card_id = ?",
                    second.protection().ciphertextAndTag(), second.card());

            Files.delete(keys.resolve("aes-" + historicalAes + ".key"));
            assertIncident(worker, admin, operator, dual, completed, secondary);
            PanManifestFixture.key(keys, "aes", historicalAes, (byte) 1);

            byte[] colliding = fingerprint(first.pan(), (byte) 4);
            operator.queryForList("SELECT pan_set_issuance(?, TRUE)", dual);
            admin.update("INSERT INTO card_pan_fingerprints VALUES (?, ?, ?, ?)",
                    UUID.randomUUID(), third.card(), secondary.toString(), colliding);
            operator.queryForList("SELECT pan_set_issuance(?, FALSE)", dual);
            assertIncident(worker, admin, operator, dual, completed, secondary);
            assertThat(aliasCount(admin, secondary)).isEqualTo(1);
            admin.update("DELETE FROM card_pan_fingerprints WHERE card_id = ? AND hmac_key_version = ?",
                    third.card(), secondary.toString());

            UUID resumed = reserve(workerSql, dual);
            assertThat(worker.runOneBatch()).isEqualTo(new PanBackfillWorker.Result(PanBackfillWorker.Status.COMPLETED, 2));
            assertThat(admin.queryForObject("SELECT outcome FROM pan_backfill_batches WHERE id = ?", String.class, resumed))
                    .isEqualTo("COMPLETED");
            assertSqlState(() -> cutover(operator, dual, completed, secondary), "55000");
            assertThat(worker.runOneBatch()).isEqualTo(new PanBackfillWorker.Result(PanBackfillWorker.Status.COMPLETED, 1));
            assertThat(worker.runOneBatch().status()).isEqualTo(PanBackfillWorker.Status.NO_BATCH);
            cutover(operator, dual, completed, secondary);
            assertThat(worker.runOneBatch().status()).isEqualTo(PanBackfillWorker.Status.RECOVERY_REQUIRED);
            operator.queryForList("SELECT pan_set_issuance(?, TRUE)", completed);

            for (var card : List.of(first, second, third)) {
                assertThat(app.queryForObject("SELECT find_card_id_by_pan_fingerprint(?, ?)", UUID.class,
                        secondary, fingerprint(card.pan(), (byte) 4))).isEqualTo(card.card());
                assertThat(admin.queryForObject("SELECT status FROM cards WHERE id = ?", String.class, card.card()))
                        .isEqualTo(card.status());
                assertThat(admin.queryForObject("SELECT ciphertext_and_tag FROM card_pan_protections WHERE card_id = ?",
                        byte[].class, card.card())).isEqualTo(card.protection().ciphertextAndTag());
                assertThat(admin.queryForObject("""
                        SELECT fingerprint FROM card_pan_fingerprints WHERE card_id = ? AND hmac_key_version = ?
                        """, byte[].class, card.card(), primary.toString())).isEqualTo(card.primary());
                assertThat(output.getAll()).doesNotContain(card.pan(), HexFormat.of().formatHex(card.primary()),
                        HexFormat.of().formatHex(card.protection().ciphertextAndTag()));
            }
            assertThat(admin.queryForObject("SELECT is_called FROM pan_nonce_counter", Boolean.class)).isFalse();
        }
    }

    private Seed seed(TransactionTemplate tx, JdbcTemplate admin, PanProtection crypto, int number,
            String type, String status, UUID aes, UUID primary) {
        UUID card = new UUID(0, number);
        UUID funding = UUID.randomUUID();
        UUID holder = UUID.randomUUID();
        String body = "95040001001510" + number;
        String pan = body + ma.cartati.issuer.card.service.PanLuhn.checkDigit(body);
        var encrypted = crypto.encrypt(card, pan.getBytes(StandardCharsets.US_ASCII), aes.toString(),
                new SecretKeySpec(PanManifestFixture.material((byte) 1), "AES"));
        byte[] fingerprint = fingerprint(pan, (byte) 3);
        tx.executeWithoutResult(transaction -> {
            admin.update("INSERT INTO funding_sources VALUES (?, ?, 0, 0, 'MAD', 'ACTIVE', 0)", funding, holder);
            boolean prepaid = type.equals("PREPAID");
            boolean virtual = type.equals("VIRTUAL");
            if (prepaid) {
                admin.update("INSERT INTO prepaid_balances VALUES (?)", funding);
            } else {
                admin.update("""
                        INSERT INTO bank_accounts (id, account_number, opened_by, opened_at) VALUES (?, ?, ?, now())
                        """, funding, String.format(java.util.Locale.ROOT, "CPT-%012d", number), holder);
            }
            admin.update("""
                    INSERT INTO cards (id, card_reference, holder_id, last4, issued_at, expiration_date,
                        card_type, status, policy_id, policy_scope, account_id, prepaid_balance_id,
                        identification_level, expires_at, max_amount_cents, single_use, version)
                    SELECT ?, ?, ?, ?, now(), CURRENT_DATE + 1, card_type, ?, id, policy_scope, ?, ?,
                        identification_level, CASE WHEN card_type = 'VIRTUAL' THEN now() + interval '1 day' END,
                        ?, ?, 0 FROM card_limit_policies WHERE revision = 1 AND policy_scope = ?
                    """, card, UUID.randomUUID(), holder, pan.substring(12), status, prepaid ? null : funding,
                    prepaid ? funding : null, virtual ? 1L : null, virtual ? false : null,
                    prepaid ? "PREPAID_ANONYMOUS" : type);
            admin.update("INSERT INTO card_pan_protections VALUES (?, 1, ?, ?, ?)",
                    card, aes.toString(), encrypted.nonce(), encrypted.ciphertextAndTag());
            admin.update("INSERT INTO card_pan_fingerprints VALUES (?, ?, ?, ?)",
                    UUID.randomUUID(), card, primary.toString(), fingerprint);
            if (prepaid && status.equals("CLOSED")) {
                admin.update("UPDATE funding_sources SET status = 'CLOSED' WHERE id = ?", funding);
                admin.update("INSERT INTO card_closures VALUES (?, ?, 'BANK_INITIATIVE', now())", card, holder);
            }
        });
        return new Seed(card, status, pan, encrypted, fingerprint);
    }

    private static void assertIncident(PanBackfillWorker worker, JdbcTemplate admin, JdbcTemplate operator,
            UUID generation, UUID nextGeneration, UUID target) {
        assertThat(worker.runOneBatch().status()).isEqualTo(PanBackfillWorker.Status.INCIDENT);
        UUID incident = admin.queryForObject("SELECT blocking_incident FROM pan_rotation_state", UUID.class);
        assertThat(incident).isNotNull();
        assertThat(admin.queryForObject("SELECT outcome FROM pan_backfill_batches WHERE id = ?", String.class, incident))
                .isEqualTo("INCIDENT");
        assertSqlState(() -> cutover(operator, generation, nextGeneration, target), "55000");
        operator.queryForList("SELECT pan_clear_rotation_incident(?, ?)", generation, incident);
    }

    private static int aliasCount(JdbcTemplate jdbc, UUID version) {
        return jdbc.queryForObject("SELECT count(*) FROM card_pan_fingerprints WHERE hmac_key_version = ?",
                Integer.class, version.toString());
    }

    private static UUID reserve(JdbcTemplate jdbc, UUID generation) {
        return jdbc.queryForObject("SELECT pan_reserve_backfill_batch(?, ?, 2)", UUID.class,
                generation, UUID.randomUUID());
    }

    private static void cutover(JdbcTemplate operator, UUID generation, UUID next, UUID target) {
        operator.queryForList("SELECT pan_transition_hmac(?, ?, ?, NULL)", generation, next, target);
    }

    private static byte[] fingerprint(String pan, byte key) {
        return PanProtection.fingerprint(pan.getBytes(StandardCharsets.US_ASCII),
                new SecretKeySpec(PanManifestFixture.material(key), "HmacSHA256"));
    }

    private static UUID register(JdbcTemplate admin, String usage, byte material) {
        UUID version = UUID.randomUUID();
        admin.update("INSERT INTO pan_key_bindings VALUES (?, ?, ?, ?)", version, ENVIRONMENT, usage,
                PanManifestFixture.control(ENVIRONMENT, usage, version, material));
        return version;
    }

    private static DriverManagerDataSource source(PostgreSQLContainer<?> database, String user, String password) {
        return new DriverManagerDataSource(database.getJdbcUrl(), user, password);
    }

    private static void assertSqlState(Runnable action, String state) {
        assertThatThrownBy(action::run).rootCause().isInstanceOfSatisfying(SQLException.class,
                failure -> assertThat(failure.getSQLState()).isEqualTo(state));
    }

    private record Seed(UUID card, String status, String pan, PanCiphertext protection, byte[] primary) {}
}
