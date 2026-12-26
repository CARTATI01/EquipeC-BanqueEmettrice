package ma.cartati.issuer.card.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.github.dockerjava.api.model.ExposedPort;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.crypto.spec.SecretKeySpec;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

@EnabledIfSystemProperty(named = "cfl33.postgres.tests", matches = "true")
@ExtendWith(OutputCaptureExtension.class)
class PanCryptographyPostgresTests {

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16")
            .withPassword(UUID.randomUUID().toString())
            .withCommand("postgres", "-c", "fsync=on").withReuse(false);
    private static final String PASSWORD = UUID.randomUUID().toString();
    private static final byte[] CANDIDATE = "9504000100000001".getBytes(StandardCharsets.US_ASCII);

    private static JdbcTemplate admin;
    private static JdbcTemplate app;
    private static DataSourceTransactionManager transactions;

    @TempDir
    Path directory;

    @BeforeAll
    static void startPostgres() {
        POSTGRES.start();
        admin = new JdbcTemplate(dataSource(POSTGRES.getUsername(), POSTGRES.getPassword()));
        admin.execute("CREATE ROLE issuer_core_app LOGIN PASSWORD '" + PASSWORD + "'");
        Flyway.configure().dataSource(jdbcUrl(POSTGRES.getDatabaseName()), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration", "classpath:db/postgresql").load().migrate();
        reconnect();
    }

    private static void reconnect() {
        admin = new JdbcTemplate(dataSource(POSTGRES.getUsername(), POSTGRES.getPassword()));
        var source = dataSource("issuer_core_app", PASSWORD);
        app = new JdbcTemplate(source);
        transactions = new DataSourceTransactionManager(source);
    }

    @AfterAll
    static void stopPostgres() {
        POSTGRES.stop();
    }

    @Test
    void checksKeyFilesUseAndPolicyGenerationWithoutDisclosingMaterial(CapturedOutput output) throws Exception {
        UUID generation = UUID.randomUUID();
        UUID aes = UUID.randomUUID();
        UUID hmac = UUID.randomUUID();
        UUID secondary = UUID.randomUUID();
        setPolicy(generation, aes, hmac, null);
        var crypto = crypto(generation);
        assertThatThrownBy(() -> prepare(crypto)).hasMessage("Card key material unavailable").hasNoCause();
        key("aes", aes, new byte[31]);
        assertThatThrownBy(() -> prepare(crypto)).hasMessage("Card key material unavailable").hasNoCause();
        byte[] aesMaterial = "fixture-aes-material-not-a-secret".substring(0, 32)
                .getBytes(StandardCharsets.US_ASCII);
        key("aes", aes, aesMaterial);
        key("hmac", hmac, aesMaterial);
        assertThatThrownBy(() -> prepare(crypto)).hasMessage("Card keys must be independent").hasNoCause();
        key("hmac", hmac, new byte[32]);
        assertThat(prepare(crypto).fingerprints()).hasSize(1);

        UUID next = UUID.randomUUID();
        assertThatThrownBy(() -> setPolicy(generation, aes, hmac, secondary)).isInstanceOf(DataAccessException.class);
        setPolicy(next, aes, hmac, secondary);
        assertThatThrownBy(() -> prepare(crypto)).hasMessageContaining("incompatible").hasNoCause();
        var generator = org.mockito.Mockito.mock(ma.cartati.issuer.card.service.PanGenerator.class);
        var repository = org.mockito.Mockito.mock(ma.cartati.issuer.card.repository.CardPanRepository.class);
        var card = org.mockito.Mockito.mock(ma.cartati.issuer.card.entity.Card.class);
        org.mockito.Mockito.when(generator.generateCandidateBytes()).thenReturn(CANDIDATE.clone());
        org.mockito.Mockito.when(card.getMaskedPan()).thenReturn("************0001");
        org.mockito.Mockito.when(card.getId()).thenReturn(UUID.randomUUID());
        var attribution = new ma.cartati.issuer.card.service.CardPanAttribution(
                generator, crypto, repository, transactions, 2);
        assertThatThrownBy(() -> attribution.execute(attempt -> attempt.assign(last4 -> card)))
                .hasMessageContaining("incompatible").hasNoCause();
        org.mockito.Mockito.verify(generator).generateCandidateBytes();
        org.mockito.Mockito.verifyNoInteractions(repository);
        assertThatThrownBy(() -> prepare(crypto(next))).hasMessage("Card key material unavailable").hasNoCause();
        byte[] secondMaterial = new byte[32];
        secondMaterial[0] = 42;
        key("hmac", secondary, secondMaterial);
        assertThat(prepare(crypto(next)).fingerprints()).hasSize(2);
        UUID freshAes = UUID.randomUUID();
        setPolicy(UUID.randomUUID(), freshAes, hmac, secondary);
        assertThatThrownBy(() -> setPolicy(UUID.randomUUID(), aes, hmac, secondary))
                .isInstanceOf(DataAccessException.class);
        assertThat(output.getAll()).doesNotContain(new String(aesMaterial, StandardCharsets.US_ASCII),
                directory.toString(), "9504000100000001");
    }

    @Test
    void policyLockSurvivesUntilEmissionTransactionCompletes() throws Exception {
        UUID generation = UUID.randomUUID();
        UUID aes = UUID.randomUUID();
        UUID hmac = UUID.randomUUID();
        setPolicy(generation, aes, hmac, null);
        byte[] aesMaterial = new byte[32];
        aesMaterial[0] = 42;
        key("aes", aes, aesMaterial);
        key("hmac", hmac, new byte[32]);
        var crypto = crypto(generation);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var holder = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
                assertThat(crypto.prepare(UUID.randomUUID(), CANDIDATE).fingerprints()).hasSize(1);
                locked.countDown();
                awaitRelease(release);
            }));
            try {
                assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
                var competing = new TransactionTemplate(new DataSourceTransactionManager(admin.getDataSource()));
                assertThatThrownBy(() -> competing.executeWithoutResult(status -> {
                    admin.execute("SET LOCAL lock_timeout = '300ms'");
                    setPolicy(UUID.randomUUID(), aes, hmac, null);
                })).isInstanceOfSatisfying(DataAccessException.class, failure ->
                        assertThat(failure.getMostSpecificCause()).isInstanceOfSatisfying(
                                java.sql.SQLException.class, sql -> assertThat(sql.getSQLState()).isEqualTo("55P03")));
            } finally {
                release.countDown();
            }
            holder.get(10, TimeUnit.SECONDS);
        }
        setPolicy(UUID.randomUUID(), aes, hmac, null);
        assertThatThrownBy(() -> app.update("UPDATE public.pan_crypto_policy SET generation = generation"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> app.queryForObject("SELECT setval('public.pan_nonce_counter', 1)", Long.class))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void noncesRemainDistinctAcrossConnectionsConcurrencyAndRollback() throws Exception {
        long rolledBack = new TransactionTemplate(transactions).execute(status -> {
            long used = nonce(new PostgresPanNonceSource(app, transactions));
            status.setRollbackOnly();
            return used;
        });
        var newSource = dataSource("issuer_core_app", PASSWORD);
        var restarted = new PostgresPanNonceSource(new JdbcTemplate(newSource), new DataSourceTransactionManager(newSource));
        assertThat(nonce(restarted)).isGreaterThan(rolledBack);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = new java.util.ArrayList<java.util.concurrent.Future<Long>>();
            for (int index = 0; index < 24; index++) {
                results.add(workers.submit(() -> nonce(restarted)));
            }
            var nonces = new java.util.ArrayList<Long>();
            for (var result : results) {
                nonces.add(result.get(15, TimeUnit.SECONDS));
            }
            assertThat(nonces).doesNotHaveDuplicates().allMatch(value -> value > rolledBack);
        }
    }

    @Test
    void refusesAllocationWhenSequenceIsExhaustedWithoutExposingSql() {
        admin.execute("CREATE DATABASE pan_nonce_capacity");
        var source = new DriverManagerDataSource(jdbcUrl("pan_nonce_capacity"),
                POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("CREATE SEQUENCE public.pan_nonce_counter START WITH 2 MAXVALUE 2 NO CYCLE");
        var allocator = new PostgresPanNonceSource(jdbc, new DataSourceTransactionManager(source));
        assertThat(nonce(allocator)).isEqualTo(2);
        assertThatThrownBy(() -> nonce(allocator)).hasMessage("Card nonce allocation unavailable").hasNoCause();
    }

    @Test
    void allocationSurvivesActualPostgresRestart() {
        var before = admin.queryForObject("SELECT pg_postmaster_start_time()", java.time.OffsetDateTime.class);
        long used = nonce(new PostgresPanNonceSource(app, transactions));
        POSTGRES.getDockerClient().restartContainerCmd(POSTGRES.getContainerId()).exec();
        await().atMost(Duration.ofSeconds(30)).ignoreExceptions().untilAsserted(() -> {
            var restarted = new JdbcTemplate(dataSource(POSTGRES.getUsername(), POSTGRES.getPassword()));
            assertThat(restarted.queryForObject("SELECT pg_postmaster_start_time()", java.time.OffsetDateTime.class))
                    .isAfter(before);
        });
        reconnect();
        assertThat(nonce(new PostgresPanNonceSource(app, transactions))).isGreaterThan(used);
    }

    private static void setPolicy(UUID generation, UUID aes, UUID hmac, UUID secondary) {
        int updated = admin.update("""
                UPDATE public.pan_crypto_policy SET generation = ?, aes_key_id = ?,
                    hmac_primary_id = ?, hmac_secondary_id = ? WHERE singleton
                """, generation, aes, hmac, secondary);
        if (updated == 0) {
            admin.update("INSERT INTO public.pan_crypto_policy VALUES (TRUE, ?, ?, ?, ?)",
                    generation, aes, hmac, secondary);
        }
    }

    @Test
    void resolvesWithOneAuthorizedVersionAndIgnoresRetiredAliases() {
        UUID generation = UUID.randomUUID();
        UUID aes = UUID.randomUUID();
        UUID active = UUID.randomUUID();
        UUID retired = UUID.randomUUID();
        UUID cardId = UUID.randomUUID();
        UUID holder = UUID.randomUUID();
        UUID funding = UUID.randomUUID();
        setPolicy(generation, aes, active, null);
        admin.update("INSERT INTO funding_sources VALUES (?, ?, 0, 0, 'MAD', 'ACTIVE', 0)", funding, holder);
        admin.update("INSERT INTO prepaid_balances VALUES (?)", funding);
        admin.update("""
                INSERT INTO cards (id, card_reference, holder_id, last4, issued_at, expiration_date,
                    card_type, status, policy_id, policy_scope, prepaid_balance_id, identification_level, version)
                SELECT ?, ?, ?, '0001', now(), CURRENT_DATE + 1,
                    'PREPAID', 'ACTIVE', id, policy_scope, ?, 'ANONYMOUS', 0
                FROM card_limit_policies WHERE policy_scope = 'PREPAID_ANONYMOUS' AND revision = 1
                """, cardId, UUID.randomUUID(), holder, funding);
        admin.update("INSERT INTO card_pan_protections VALUES (?, 1, ?, ?, ?)",
                cardId, aes.toString(), new byte[12], new byte[32]);
        var key = new SecretKeySpec(new byte[32], "HmacSHA256");
        byte[] fingerprint = PanProtection.fingerprint(CANDIDATE, key);
        for (UUID version : java.util.List.of(active, retired)) {
            admin.update("INSERT INTO card_pan_fingerprints VALUES (?, ?, ?, ?)",
                    UUID.randomUUID(), cardId, version.toString(), fingerprint);
        }
        assertThat(app.queryForObject("SELECT public.find_card_id_by_pan_fingerprint(?, ?)",
                UUID.class, retired, fingerprint)).isNull();

        var cards = org.mockito.Mockito.mock(ma.cartati.issuer.card.repository.CardRepository.class);
        var card = org.mockito.Mockito.mock(ma.cartati.issuer.card.entity.PrepaidCard.class);
        var policy = org.mockito.Mockito.mock(ma.cartati.issuer.card.entity.CardLimitPolicy.class);
        org.mockito.Mockito.when(card.getId()).thenReturn(cardId);
        org.mockito.Mockito.when(card.getPolicy()).thenReturn(policy);
        org.mockito.Mockito.when(cards.findById(cardId)).thenReturn(java.util.Optional.of(card));
        var resolver = new PanCardResolver(app, cards, version -> {
            assertThat(version).isEqualTo(active);
            return java.util.Optional.of(key);
        }, ignored -> {}, generation, transactions);
        assertThat(resolver.resolve(CANDIDATE.clone()).orElseThrow().cardId()).isEqualTo(cardId);
    }

    private PanCryptography crypto(UUID generation) {
        return new PanCryptography(app, new PanKeyFiles(directory)::read, generation,
                new PanProtection(new PostgresPanNonceSource(app, transactions)));
    }

    private static PanCryptography.ProtectedPan prepare(PanCryptography crypto) {
        return new TransactionTemplate(transactions).execute(status -> crypto.prepare(UUID.randomUUID(), CANDIDATE));
    }

    private void key(String use, UUID id, byte[] content) throws Exception {
        Path file = Files.write(directory.resolve(use + "-" + id + ".key"), content);
        if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        }
    }

    private static DriverManagerDataSource dataSource(String user, String password) {
        return new DriverManagerDataSource(jdbcUrl(POSTGRES.getDatabaseName()), user, password);
    }

    private static String jdbcUrl(String database) {
        var network = POSTGRES.getDockerClient().inspectContainerCmd(POSTGRES.getContainerId())
                .exec().getNetworkSettings();
        String port = network.getPorts().getBindings().get(ExposedPort.tcp(5432))[0].getHostPortSpec();
        return "jdbc:postgresql://" + POSTGRES.getHost() + ":" + port + "/" + database + "?connectTimeout=3";
    }

    private static long nonce(PostgresPanNonceSource allocator) {
        byte[] nonce = allocator.nextNonce("fixture-key");
        assertThat(nonce).hasSize(12);
        return ByteBuffer.wrap(nonce).getLong(4);
    }

    private static void awaitRelease(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(failure);
        }
    }
}
