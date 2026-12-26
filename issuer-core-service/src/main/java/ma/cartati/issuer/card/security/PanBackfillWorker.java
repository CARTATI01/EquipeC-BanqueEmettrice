package ma.cartati.issuer.card.security;

import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.UUID;
import javax.sql.DataSource;
import ma.cartati.issuer.card.service.PanLuhn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** One manually invoked batch. Its source must open a new, non-pooled worker connection. */
public final class PanBackfillWorker {

    private final DataSource source;
    private final Path directory;
    private final String trustKey;
    private final String environment;
    private final UUID generation;
    private final int batchSize;

    public PanBackfillWorker(DataSource source, Path directory, String trustKey,
            String environment, UUID generation, int batchSize) {
        if (!directory.isAbsolute() || batchSize < 1 || batchSize > 100) {
            throw new IllegalArgumentException("Invalid PAN backfill configuration");
        }
        this.source = source;
        this.directory = directory;
        this.trustKey = trustKey;
        this.environment = environment;
        this.generation = generation;
        this.batchSize = batchSize;
    }

    public Result runOneBatch() {
        try (var connection = source.getConnection()) {
            var session = new SingleConnectionDataSource(connection, true);
            var jdbc = new JdbcTemplate(session);
            if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT pg_try_advisory_lock(62428, 1)", Boolean.class))) {
                return new Result(Status.BUSY, 0);
            }
            try {
                return runLocked(jdbc, session);
            } finally {
                jdbc.queryForObject("SELECT pg_advisory_unlock(62428, 1)", Boolean.class);
            }
        } catch (SQLException | RuntimeException failure) {
            return new Result(Status.RECOVERY_REQUIRED, 0);
        }
    }

    private Result runLocked(JdbcTemplate jdbc, DataSource session) {
        var keys = new ManifestPanKeys(jdbc, directory, trustKey, environment, generation);
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(session));
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        UUID batch = transaction.execute(status -> jdbc.queryForObject(
                "SELECT public.pan_reserve_backfill_batch(?, ?, ?)", UUID.class,
                generation, UUID.randomUUID(), batchSize));
        if (batch == null) {
            return new Result(Status.NO_BATCH, 0);
        }
        try {
            return transaction.execute(status -> process(jdbc, keys, batch));
        } catch (RuntimeException failure) {
            // Keep the session lock until the incident and batch disposition are committed.
            transaction.executeWithoutResult(status -> jdbc.queryForList(
                    "SELECT public.pan_fail_backfill_batch(?, ?)", generation, batch));
            return new Result(Status.INCIDENT, 0);
        }
    }

    private Result process(JdbcTemplate jdbc, ManifestPanKeys keys, UUID batch) {
        var crypto = new PanProtection(ignored -> {
            throw new IllegalStateException("PAN backfill cannot encrypt");
        });
        var rows = jdbc.query("SELECT * FROM public.pan_load_backfill_batch(?, ?)",
                (row, index) -> new Protection(row.getObject("card_id", UUID.class),
                        row.getInt("format_version"), row.getString("aes_key_id"),
                        row.getBytes("nonce"), row.getBytes("ciphertext_and_tag"),
                        row.getObject("primary_version", UUID.class), row.getBytes("primary_fingerprint"),
                        row.getObject("secondary_version", UUID.class)), generation, batch);
        try {
            for (Protection row : rows) {
                migrate(jdbc, keys, crypto, batch, row);
            }
            jdbc.queryForList("SELECT public.pan_complete_backfill_batch(?, ?)", generation, batch);
            return new Result(Status.COMPLETED, rows.size());
        } finally {
            for (Protection row : rows) {
                wipe(row.nonce());
                wipe(row.ciphertext());
                wipe(row.primaryFingerprint());
            }
        }
    }

    private void migrate(JdbcTemplate jdbc, ManifestPanKeys keys, PanProtection crypto, UUID batch, Protection row) {
        byte[] aes = null;
        byte[] pan = null;
        byte[] primary = null;
        byte[] secondary = null;
        byte[] primaryMaterial = null;
        byte[] secondaryMaterial = null;
        try {
            if (row.format() != 1 || row.primaryFingerprint() == null) {
                throw new IllegalStateException("PAN backfill integrity check refused");
            }
            aes = keys.read(UUID.fromString(row.aesId()), "aes");
            var primaryKey = keys.findVerified(row.primaryVersion()).orElseThrow();
            var secondaryKey = keys.findVerified(row.secondaryVersion()).orElseThrow();
            primaryMaterial = primaryKey.getEncoded();
            secondaryMaterial = secondaryKey.getEncoded();
            if (MessageDigest.isEqual(aes, primaryMaterial) || MessageDigest.isEqual(aes, secondaryMaterial)
                    || MessageDigest.isEqual(primaryMaterial, secondaryMaterial)) {
                throw new IllegalStateException("PAN backfill key separation refused");
            }
            pan = crypto.decrypt(row.card(), new PanCiphertext(row.aesId(), row.nonce(), row.ciphertext()),
                    PanKeyFiles.key(aes, "AES"));
            if (!PanLuhn.isValidAscii(pan)) {
                throw new IllegalStateException("PAN backfill integrity check refused");
            }
            primary = PanProtection.fingerprint(pan, primaryKey);
            if (!MessageDigest.isEqual(primary, row.primaryFingerprint())) {
                throw new IllegalStateException("PAN backfill integrity check refused");
            }
            secondary = PanProtection.fingerprint(pan, secondaryKey);
            jdbc.queryForList("SELECT public.pan_insert_backfill_alias(?, ?, ?, ?, ?)",
                    generation, batch, row.card(), UUID.randomUUID(), secondary);
        } finally {
            wipe(aes);
            wipe(pan);
            wipe(primary);
            wipe(secondary);
            wipe(primaryMaterial);
            wipe(secondaryMaterial);
        }
    }

    private static void wipe(byte[] data) {
        if (data != null) {
            Arrays.fill(data, (byte) 0);
        }
    }

    public enum Status {
        COMPLETED, NO_BATCH, BUSY, INCIDENT, RECOVERY_REQUIRED
    }

    public record Result(Status status, int migrated) {}

    private record Protection(UUID card, int format, String aesId, byte[] nonce, byte[] ciphertext,
                              UUID primaryVersion, byte[] primaryFingerprint, UUID secondaryVersion) {}

    public static void main(String[] args) {
        if (!"true".equals(System.getenv("PAN_BACKFILL_ENABLED"))) {
            return;
        }
        // Standalone CLI deliberately emits only a controlled status and count.
        if (org.slf4j.LoggerFactory.getILoggerFactory() instanceof ch.qos.logback.classic.LoggerContext context) {
            context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).setLevel(ch.qos.logback.classic.Level.OFF);
        }
        try {
            var source = new DriverManagerDataSource(required("PAN_BACKFILL_JDBC_URL"),
                    required("PAN_BACKFILL_DB_USER"), required("PAN_BACKFILL_DB_PASSWORD"));
            var worker = new PanBackfillWorker(source, Path.of(required("PAN_BACKFILL_KEY_DIRECTORY")),
                    required("PAN_BACKFILL_TRUST_KEY"), required("PAN_BACKFILL_ENVIRONMENT"),
                    UUID.fromString(required("PAN_BACKFILL_GENERATION")),
                    Integer.parseInt(System.getenv().getOrDefault("PAN_BACKFILL_BATCH_SIZE", "25")));
            var result = worker.runOneBatch();
            System.out.println(result.status() + " " + result.migrated());
            if (result.status() != Status.COMPLETED && result.status() != Status.NO_BATCH) {
                System.exit(1);
            }
        } catch (RuntimeException failure) {
            System.out.println("RECOVERY_REQUIRED");
            System.exit(1);
        }
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Invalid PAN backfill configuration");
        }
        return value;
    }
}
