package ma.cartati.issuer.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class UniqueConstraintTests {

    @Test
    void recognizesOnlyTheTargetedPostgresConstraintAndSqlState() {
        assertThat(UniqueConstraint.IDENTITY_CLIENT.matches(
                failure("23505", "uk_identity_verifications_client_id"))).isTrue();
        assertThat(UniqueConstraint.IDEMPOTENCY_SCOPE.matches(
                failure("23505", "uk_idempotency_records_scope_key"))).isTrue();
        assertThat(UniqueConstraint.IDEMPOTENCY_SCOPE.matches(failure("23505", "another_unique_constraint"))).isFalse();
        assertThat(UniqueConstraint.IDEMPOTENCY_SCOPE.matches(
                failure("23505", "uk_idempotency_records_scope_key_INDEX_6"))).isFalse();
        assertThat(UniqueConstraint.IDEMPOTENCY_SCOPE.matches(
                failure("23514", "uk_idempotency_records_scope_key"))).isFalse();
        assertThat(UniqueConstraint.IDEMPOTENCY_SCOPE.matches(failure("23505", null))).isFalse();
    }

    private static RuntimeException failure(String sqlState, String constraint) {
        return new DataIntegrityViolationException("integrity error", new ConstraintViolationException(
                "integrity error", new SQLException("SQL detail", sqlState), constraint));
    }
}
