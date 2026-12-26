package ma.cartati.issuer.deposit.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import ma.cartati.issuer.account.entity.BankAccount;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.deposit.entity.Deposit;
import ma.cartati.issuer.deposit.repository.DepositRepository;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.idempotency.service.IdempotencyService.IdempotencyConflictException;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Request;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Response;
import ma.cartati.issuer.identity.service.AuthenticatedIdentityContext;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;
import ma.cartati.issuer.ledger.service.LedgerEntryService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DepositService {
    private final AuthenticatedIdentityContext authentication;
    private final FundingSourceRepository sources;
    private final DepositRepository deposits;
    private final LedgerEntryService ledger;
    private final AuditEventWriter audit;
    private final IdempotencyService idempotency;
    private final Clock clock;

    public DepositService(AuthenticatedIdentityContext authentication, FundingSourceRepository sources,
                          DepositRepository deposits, LedgerEntryService ledger, AuditEventWriter audit,
                          IdempotencyService idempotency, @Qualifier("bankAccountClock") Clock clock) {
        this.authentication = authentication;
        this.sources = sources;
        this.deposits = deposits;
        this.ledger = ledger;
        this.audit = audit;
        this.idempotency = idempotency;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.NEVER)
    public Result deposit(UUID accountId, String operationId, long cents, String currency, String key) {
        var actor = authentication.currentActor().orElseThrow(
                () -> new AuthenticationCredentialsNotFoundException("Deposit requires authentication"));
        if (!"AGENT".equals(actor.role())) {
            throw new AccessDeniedException("Deposit requires an agent");
        }
        Instant createdAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var proposed = new Deposit(accountId, operationId, BigDecimal.valueOf(cents, 2), currency, actor.id(), createdAt);
        var request = new Request(actor.id().toString(), "ACCOUNT_DEPOSIT", accountId.toString(), key,
                cents + ":" + currency + ":" + operationId, createdAt);
        var response = idempotency.executeReadCommitted(request, () -> apply(proposed));
        return new Result(accountId, operationId, cents, currency, Instant.parse(response.snapshot()));
    }

    private Response apply(Deposit proposed) {
        var source = sources.findByIdForUpdate(proposed.getBankAccountId()).orElse(null);
        if (!(source instanceof BankAccount account)) {
            throw new DepositRejection(DepositRejection.Code.ACCOUNT_NOT_FOUND);
        }
        var previous = deposits.findByAccountAndOperation(account.getId(), proposed.getOperationId());
        if (previous.isPresent()) {
            Deposit existing = previous.get();
            if (!existing.getPerformedBy().equals(proposed.getPerformedBy())
                    || existing.getAmount().compareTo(proposed.getAmount()) != 0
                    || !existing.getCurrency().equals(proposed.getCurrency())) {
                throw new IdempotencyConflictException();
            }
            return new Response(201, existing.getCreatedAt().toString());
        }
        switch (account.getStatus()) {
            case BLOCKED -> throw new DepositRejection(DepositRejection.Code.ACCOUNT_BLOCKED);
            case CLOSED -> throw new DepositRejection(DepositRejection.Code.ACCOUNT_CLOSED);
            case ACTIVE -> { }
        }
        try {
            account.credit(proposed.getAmount());
        } catch (IllegalStateException failure) {
            throw new DepositRejection(DepositRejection.Code.DEPOSIT_BALANCE_LIMIT_EXCEEDED);
        }
        deposits.insert(proposed);
        ledger.record(account, proposed.getOperationId(), null, proposed.getAmount(),
                LedgerEntryType.DEPOSIT, null, proposed.getCreatedAt());
        audit.recordSuccess(AuditAction.ACCOUNT_DEPOSIT, account.getId(), null);
        return new Response(201, proposed.getCreatedAt().toString());
    }

    public record Result(UUID accountId, String operationId, long amount, String currency, Instant createdAt) {
    }
}
