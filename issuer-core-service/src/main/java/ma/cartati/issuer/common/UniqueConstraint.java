package ma.cartati.issuer.common;

import java.util.regex.Pattern;
import org.hibernate.exception.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public enum UniqueConstraint {
    IDENTITY_CLIENT("uk_identity_verifications_client_id"),
    IDEMPOTENCY_SCOPE("uk_idempotency_records_scope_key"),
    LEDGER_OPERATION("uk_ledger_entries_source_type_operation"),
    CARD_PAN_FINGERPRINT("uk_card_pan_fingerprint"),
    OPEN_PREPAID_HOLDER("uk_cards_open_prepaid_holder");

    private static final Logger log = LoggerFactory.getLogger(UniqueConstraint.class);
    private static final String UNIQUE_VIOLATION = "23505";

    private final String constraintName;
    private final Pattern h2IndexName;

    UniqueConstraint(String name) {
        // PostgreSQL returns the constraint name. H2 can return its generated index name.
        constraintName = name;
        h2IndexName = Pattern.compile("(?:PUBLIC\\.)?" + Pattern.quote(name) + "_INDEX_[A-Z0-9]+",
                Pattern.CASE_INSENSITIVE);
    }

    public boolean matches(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException violation
                    && UNIQUE_VIOLATION.equals(violation.getSQLState())
                    && matchesName(violation)) {
                log.debug("Database uniqueness conflict: constraint={}, SQLState={}", this, UNIQUE_VIOLATION);
                return true;
            }
        }
        return false;
    }

    private boolean matchesName(ConstraintViolationException violation) {
        String name = violation.getConstraintName();
        if (name == null) {
            return false;
        }
        return constraintName.equalsIgnoreCase(name.strip())
                || (violation.getSQLException().getClass().getName().startsWith("org.h2.")
                        && h2IndexName.matcher(name.strip()).matches());
    }
}
