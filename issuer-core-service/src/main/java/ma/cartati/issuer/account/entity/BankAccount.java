package ma.cartati.issuer.account.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import ma.cartati.issuer.funding.entity.FundingSource;

@Entity
@Table(name = "bank_accounts")
public class BankAccount extends FundingSource {

    private static final Currency MAD = Currency.getInstance("MAD");
    private static final Pattern ACCOUNT_NUMBER = Pattern.compile("CPT-[0-9]{12}");

    @Column(name = "account_number", nullable = false, unique = true, updatable = false, length = 16)
    private String accountNumber;

    @Column(name = "opened_by", nullable = false, updatable = false)
    private UUID openedBy;

    @Column(name = "opened_at", nullable = false, updatable = false)
    private Instant openedAt;

    @Column(name = "closed_by")
    private UUID closedBy;

    @Column(name = "closed_at")
    private Instant closedAt;

    protected BankAccount() {
    }

    public BankAccount(UUID holderId, String accountNumber, UUID openedBy, Instant openedAt) {
        super(holderId, MAD);
        if (accountNumber == null || !ACCOUNT_NUMBER.matcher(accountNumber).matches()) {
            throw new IllegalArgumentException("Invalid bank account number");
        }
        this.accountNumber = accountNumber;
        this.openedBy = Objects.requireNonNull(openedBy, "openedBy");
        this.openedAt = Objects.requireNonNull(openedAt, "openedAt");
    }

    @Override
    public void close() {
        throw new IllegalStateException("Closing a bank account requires the agent and decision time");
    }

    public void close(UUID agentId, Instant closedAt) {
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(closedAt, "closedAt");
        if (closedAt.isBefore(openedAt)) {
            throw new IllegalArgumentException("Closure cannot precede opening");
        }
        super.close();
        this.closedBy = agentId;
        this.closedAt = closedAt;
    }

    public String getAccountNumber() {
        return accountNumber;
    }

    public UUID getOpenedBy() {
        return openedBy;
    }

    public Instant getOpenedAt() {
        return openedAt;
    }

    public UUID getClosedBy() {
        return closedBy;
    }

    public Instant getClosedAt() {
        return closedAt;
    }
}
