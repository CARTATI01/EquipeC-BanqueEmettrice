package ma.cartati.reconciliation.compensation.repository;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class CompensationImportKeyRepository {
    private final JdbcTemplate jdbc;

    public CompensationImportKeyRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Binding> find(String key) {
        return jdbc.query("""
                SELECT f.file_id, k.content_hash FROM compensation_import_keys k
                JOIN compensation_files f ON f.id = k.file_pk WHERE k.idempotency_key_hash = ?
                """, (row, number) -> new Binding(row.getString(1), row.getString(2)), key).stream().findFirst();
    }

    public Optional<String> findHash(UUID file) {
        return jdbc.query("SELECT content_hash FROM compensation_import_keys WHERE file_pk = ? FETCH FIRST 1 ROW ONLY",
                (row, number) -> row.getString(1), file).stream().findFirst();
    }

    public void insert(String key, UUID file, String hash) {
        jdbc.update("INSERT INTO compensation_import_keys (idempotency_key_hash, file_pk, content_hash) VALUES (?, ?, ?)",
                key, file, hash);
    }

    public record Binding(String fileId, String contentHash) {}
}
