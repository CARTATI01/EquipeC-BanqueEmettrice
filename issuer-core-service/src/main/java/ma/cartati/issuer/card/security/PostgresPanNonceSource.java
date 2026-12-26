package ma.cartati.issuer.card.security;

import java.nio.ByteBuffer;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

final class PostgresPanNonceSource implements PanProtection.NonceSource {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate reservation;

    PostgresPanNonceSource(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        reservation = new TransactionTemplate(transactionManager);
        reservation.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        reservation.setReadOnly(false);
    }

    @Override
    public byte[] nextNonce(String keyVersion) {
        try {
            Long value = reservation.execute(status -> {
                jdbc.execute("SET LOCAL synchronous_commit = on");
                if (!"on".equals(jdbc.queryForObject("SHOW fsync", String.class))) {
                    throw unavailable();
                }
                return jdbc.queryForObject("SELECT nextval('public.pan_nonce_counter')", Long.class);
            });
            if (value == null || value <= 0) {
                throw unavailable();
            }
            return ByteBuffer.allocate(12).putInt(0).putLong(value).array();
        } catch (DataAccessException | TransactionException failure) {
            throw unavailable();
        }
    }

    private static IllegalStateException unavailable() {
        return new IllegalStateException("Card nonce allocation unavailable");
    }
}
