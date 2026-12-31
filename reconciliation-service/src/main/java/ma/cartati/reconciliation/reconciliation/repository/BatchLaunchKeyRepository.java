package ma.cartati.reconciliation.reconciliation.repository;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class BatchLaunchKeyRepository {
    private final JdbcTemplate jdbc;

    public BatchLaunchKeyRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public Optional<UUID> find(UUID actor, String keyHash) {
        return jdbc.query("""
                SELECT batch_id FROM reconciliation_batch_launch_keys WHERE actor_id = ? AND key_hash = ?
                """, (row, index) -> row.getObject(1, UUID.class), actor, keyHash).stream().findFirst();
    }

    public void insert(UUID actor, String keyHash, UUID batch) {
        jdbc.update("INSERT INTO reconciliation_batch_launch_keys(actor_id,key_hash,batch_id) VALUES (?,?,?)",
                actor, keyHash, batch);
    }
}
