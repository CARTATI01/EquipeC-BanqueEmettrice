package ma.cartati.issuer.account.service;

import java.math.BigDecimal;
import ma.cartati.issuer.ledger.entity.LedgerEntry;
import org.springframework.data.domain.Page;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import ma.cartati.issuer.account.entity.BankAccount;
import ma.cartati.issuer.account.enums.AccountBlockReason;
import ma.cartati.issuer.account.enums.AccountClosureReason;
import ma.cartati.issuer.account.enums.AccountUnblockReason;
import ma.cartati.issuer.account.repository.BankAccountNumberGenerator;
import ma.cartati.issuer.account.repository.BankAccountRepository;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.audit.enums.AuditReasonCode;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.funding.enums.FundingSourceStatus;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.idempotency.service.IdempotencyService.IdempotencyConflictException;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Request;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Response;
import ma.cartati.issuer.identity.entity.IdentityVerification;
import ma.cartati.issuer.identity.repository.IdentityVerificationRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class BankAccountService {
    private static final String OPERATION = "BANK_ACCOUNT_OPENING";
    private static final String OPENING_SCOPE = "ACCOUNT_OPENING";
    private static final Set<String> INACTIVE_STATUSES = Set.of("BLOCKED", "PENDING_ACTIVATION",
            "BLOCKED_PENDING_ACTIVATION", "TEMPORARILY_BLOCKED", "TEMPORARILY_BLOCKED_PENDING_ACTIVATION");

    private final AccountOpeningAccess access;
    private final IdentityVerificationRepository identities;
    private final BankAccountRepository accounts;
    private final BankAccountNumberGenerator numbers;
    private final IdempotencyService idempotency;
    private final AuditEventWriter audit;
    private final Clock clock;
    private final BankAccountConsultation consultation;
    private final BankAccountStatusOperations statusOperations;
    private final BankAccountClosure closure;

    public BankAccountService(AccountOpeningAccess access, IdentityVerificationRepository identities,
                              BankAccountRepository accounts, BankAccountNumberGenerator numbers,
                              IdempotencyService idempotency, AuditEventWriter audit,
                              @Qualifier("bankAccountClock") Clock clock, BankAccountConsultation consultation,
                              BankAccountStatusOperations statusOperations, BankAccountClosure closure) {
        this.access = access;
        this.identities = identities;
        this.accounts = accounts;
        this.numbers = numbers;
        this.idempotency = idempotency;
        this.audit = audit;
        this.clock = clock;
        this.consultation = consultation;
        this.statusOperations = statusOperations;
        this.closure = closure;
    }

    @Transactional(propagation = Propagation.NEVER)
    public ClosedAccount closeAccount(UUID accountId, AccountClosureReason reason, String idempotencyKey) {
        return closure.close(accountId, reason, idempotencyKey);
    }

    @Transactional(propagation = Propagation.NEVER)
    public AccountStatusChange blockAccount(UUID accountId, AccountBlockReason reason, String idempotencyKey) {
        return statusOperations.block(accountId, reason, idempotencyKey);
    }

    @Transactional(propagation = Propagation.NEVER)
    public AccountStatusChange unblockAccount(UUID accountId, AccountUnblockReason reason, String idempotencyKey) {
        return statusOperations.unblock(accountId, reason, idempotencyKey);
    }

    @Transactional(propagation = Propagation.NEVER)
    public List<AccountView> getMyAccounts() {
        return consultation.getMyAccounts();
    }

    @Transactional(propagation = Propagation.NEVER)
    public List<AccountView> getClientAccounts(UUID clientId) {
        return consultation.getClientAccounts(clientId);
    }

    @Transactional(propagation = Propagation.NEVER)
    public AccountView getAccount(UUID accountId) {
        return consultation.getAccount(accountId);
    }

    @Transactional(propagation = Propagation.NEVER)
    public BalanceView getBalance(UUID accountId) {
        return consultation.getBalance(accountId);
    }

    @Transactional(propagation = Propagation.NEVER)
    public Page<LedgerEntry> getOperations(UUID accountId, int page, int size) {
        return consultation.getOperations(accountId, page, size);
    }

    @Transactional(propagation = Propagation.NEVER)
    public OpenedAccount openAccount(UUID clientId, String idempotencyKey) {
        var agent = access.authenticatedActor().orElseThrow(
                () -> new AuthenticationCredentialsNotFoundException("Authenticated agent required"));
        Objects.requireNonNull(clientId, "clientId");
        if (!"AGENT".equals(agent.role())) {
            auditFailure(clientId, AuditReasonCode.BUSINESS_RULE_REJECTED);
            throw new AccessDeniedException("Account opening requires AGENT");
        }
        var request = new Request(agent.id().toString(), OPERATION, OPENING_SCOPE, idempotencyKey,
                "clientId=" + clientId, clock.instant());
        try {
            var historical = idempotency.replay(request);
            if (historical.isPresent()) {
                return OpenedAccount.restore(clientId, historical.orElseThrow());
            }
            requireEligibleClient(clientId);
            var response = idempotency.execute(request, () -> createAccount(clientId, agent.id()));
            return OpenedAccount.restore(clientId, response);
        } catch (OpeningRejected rejection) {
            try {
                var historical = idempotency.replay(request);
                if (historical.isPresent()) {
                    return OpenedAccount.restore(clientId, historical.orElseThrow());
                }
            } catch (IdempotencyConflictException conflict) {
                auditFailure(clientId, AuditReasonCode.BUSINESS_RULE_REJECTED);
                throw conflict;
            } catch (RuntimeException unavailable) {
                // Preserve the original refusal if the second lookup cannot complete.
            }
            auditFailure(clientId, AuditReasonCode.BUSINESS_RULE_REJECTED);
            throw rejection;
        } catch (IdempotencyConflictException conflict) {
            auditFailure(clientId, AuditReasonCode.BUSINESS_RULE_REJECTED);
            throw conflict;
        } catch (RuntimeException failure) {
            auditFailure(clientId, AuditReasonCode.TECHNICAL_FAILURE);
            throw failure;
        }
    }

    private void requireEligibleClient(UUID clientId) {
        var target = access.findTarget(clientId).orElseThrow(() -> new OpeningRejected(Refusal.CLIENT_NOT_FOUND));
        if (!"CLIENT".equals(target.role())) {
            throw new OpeningRejected(Refusal.TARGET_NOT_CLIENT);
        }
        if (!"ACTIVE".equals(target.status())) {
            if (target.status() == null || !INACTIVE_STATUSES.contains(target.status())) {
                throw new OpeningUnavailable();
            }
            throw new OpeningRejected(Refusal.CLIENT_NOT_ACTIVE);
        }
    }

    private Response createAccount(UUID clientId, UUID agentId) {
        if (identities.findByClientId(clientId).filter(IdentityVerification::isVerified).isEmpty()) {
            throw new OpeningRejected(Refusal.IDENTITY_NOT_VERIFIED);
        }
        Instant openedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var account = accounts.save(new BankAccount(clientId, numbers.nextAccountNumber(), agentId, openedAt));
        audit.recordSuccess(AuditAction.ACCOUNT_OPENING, account.getId(), null);
        return new Response(201, account.getId() + "|" + account.getAccountNumber() + "|" + openedAt);
    }

    private void auditFailure(UUID clientId, AuditReasonCode reason) {
        audit.recordFailedAttempt(AuditAction.ACCOUNT_OPENING, clientId, null, reason);
    }

    public static final class OpeningUnavailable extends IllegalStateException {
        private OpeningUnavailable() {
            super("User Service returned no recognized client status");
        }
    }

    public enum Refusal { CLIENT_NOT_FOUND, TARGET_NOT_CLIENT, CLIENT_NOT_ACTIVE, IDENTITY_NOT_VERIFIED }

    public static final class OpeningRejected extends RuntimeException {
        private final Refusal reason;

        private OpeningRejected(Refusal reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Refusal reason() {
            return reason;
        }
    }

    public record OpenedAccount(UUID id, UUID clientId, String accountNumber, Instant openedAt) {
        private static OpenedAccount restore(UUID clientId, Response response) {
            String[] fields = response.snapshot().split("\\|", -1);
            try {
                if (response.status() != 201 || fields.length != 3 || !fields[1].matches("CPT-[0-9]{12}")) {
                    throw new IllegalArgumentException();
                }
                return new OpenedAccount(UUID.fromString(fields[0]), clientId, fields[1], Instant.parse(fields[2]));
            } catch (RuntimeException invalid) {
                throw new IllegalStateException("Invalid account opening snapshot");
            }
        }

        public Currency currency() { return Currency.getInstance("MAD"); }
        public FundingSourceStatus status() { return FundingSourceStatus.ACTIVE; }
        public BigDecimal bookedBalance() { return BigDecimal.ZERO.setScale(2); }
        public BigDecimal reservedAmount() { return BigDecimal.ZERO.setScale(2); }
        public BigDecimal availableBalance() { return BigDecimal.ZERO.setScale(2); }
    }
}
