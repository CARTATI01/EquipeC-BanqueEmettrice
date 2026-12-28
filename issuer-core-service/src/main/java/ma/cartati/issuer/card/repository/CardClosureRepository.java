package ma.cartati.issuer.card.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class CardClosureRepository {
    private final JdbcTemplate jdbc;

    public CardClosureRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(UUID cardId, UUID agentId, String reason, Instant closedAt) {
        jdbc.update("INSERT INTO card_closures (card_id, agent_id, reason, closed_at) VALUES (?, ?, ?, ?)",
                cardId, agentId, reason, Timestamp.from(closedAt));
    }
}
