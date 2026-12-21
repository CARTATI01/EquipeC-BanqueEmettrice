package ma.cartati.issuer.account.repository;

import java.sql.SQLException;
import java.util.Locale;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class BankAccountNumberGenerator {

    private final JdbcTemplate jdbc;

    public BankAccountNumberGenerator(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String nextAccountNumber() {
        Long number;
        try {
            number = jdbc.queryForObject("SELECT nextval('bank_account_number_seq')", Long.class);
        } catch (DataAccessException failure) {
            if (failure.getRootCause() instanceof SQLException sql
                    && ("2200H".equals(sql.getSQLState()) || sql.getErrorCode() == 90006)) {
                throw new IllegalStateException("Bank account number sequence exhausted", failure);
            }
            throw failure;
        }
        if (number == null || number < 1 || number > 999_999_999_999L) {
            throw new IllegalStateException("Bank account number sequence returned an invalid value");
        }
        return String.format(Locale.ROOT, "CPT-%012d", number);
    }
}
