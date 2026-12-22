package ma.cartati.issuer.account.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import ma.cartati.issuer.account.entity.BankAccount;
import ma.cartati.issuer.account.enums.AccountClosureReason;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.audit.enums.AuditBusinessReason;
import ma.cartati.issuer.audit.enums.AuditReasonCode;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.funding.enums.FundingSourceStatus;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.idempotency.service.IdempotencyService.IdempotencyConflictException;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Request;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Response;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.stereotype.Component;

@Component
public class BankAccountClosure {
    private static final AuditAction ACTION = AuditAction.ACCOUNT_CLOSURE;
    private static final String OPERATION = "BANK_ACCOUNT_CLOSURE";
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);
    private final AccountOpeningAccess access;
    private final FundingSourceRepository fundingSources;
    private final IdempotencyService idempotency;
    private final AuditEventWriter audit;
    private final Optional<PendingOperationClosureCheck> pendingOperations;
    private final Optional<LinkedCardClosureCheck> linkedCards;
    private final Clock clock;

    public BankAccountClosure(AccountOpeningAccess access, FundingSourceRepository fundingSources,
                              IdempotencyService idempotency, AuditEventWriter audit,
                              Optional<PendingOperationClosureCheck> pendingOperations,
                              Optional<LinkedCardClosureCheck> linkedCards, @Qualifier("bankAccountClock") Clock clock) {
        this.access = access;
        this.fundingSources = fundingSources;
        this.idempotency = idempotency;
        this.audit = audit;
        this.pendingOperations = pendingOperations;
        this.linkedCards = linkedCards;
        this.clock = clock;
    }

    ClosedAccount close(UUID id, AccountClosureReason reason, String key) {
        var actor = access.authenticatedActor().orElseThrow(
                () -> new AuthenticationCredentialsNotFoundException("Authentification requise"));
        if (!"AGENT".equals(actor.role())) {
            reject(id);
            throw new AccessDeniedException("Clôture réservée aux agents");
        }
        if (id == null || reason == null || key == null || key.length() < 16 || key.length() > 128) {
            reject(id);
            throw new IllegalArgumentException("Demande invalide");
        }
        var request = new Request(actor.id().toString(), OPERATION, id.toString(), key,
                "action=ACCOUNT_CLOSURE|accountId=" + id + "|reason=" + reason.name(), clock.instant());
        try {
            var response = execute(request, () -> closeLocked(id, actor.id(), reason));
            return restore(id, actor.id(), response);
        } catch (BankAccountReadException | IdempotencyConflictException refusal) {
            reject(id);
            throw refusal;
        } catch (AccountStatusException failure) {
            audit.recordFailedAttempt(ACTION, id, null, failure.code() == AccountStatusException.Code.ACCOUNT_OPERATION_UNAVAILABLE
                    ? AuditReasonCode.TECHNICAL_FAILURE : AuditReasonCode.BUSINESS_RULE_REJECTED);
            throw failure;
        } catch (RuntimeException failure) {
            audit.recordFailedAttempt(ACTION, id, null, AuditReasonCode.TECHNICAL_FAILURE);
            throw new AccountStatusException(AccountStatusException.Code.ACCOUNT_OPERATION_UNAVAILABLE);
        }
    }

    private Response execute(Request request, Supplier<Response> write) {
        try {
            return idempotency.executeReadCommitted(request, write);
        } catch (AccountStatusException failure) {
            if (failure.code() != AccountStatusException.Code.ACCOUNT_CLOSED) {
                throw failure;
            }
            return idempotency.replay(request).orElseThrow(() -> failure);
        }
    }

    private Response closeLocked(UUID id, UUID agent, AccountClosureReason reason) {
        var source = fundingSources.findByIdForUpdate(id).orElse(null);
        if (!(source instanceof BankAccount account)) {
            throw new BankAccountReadException(BankAccountReadException.Kind.ACCOUNT_NOT_FOUND);
        }
        switch (account.getStatus()) {
            case CLOSED -> throw new AccountStatusException(AccountStatusException.Code.ACCOUNT_CLOSED);
            case BLOCKED -> throw new AccountStatusException(AccountStatusException.Code.ACCOUNT_BLOCKED);
            case ACTIVE -> { }
        }
        if (account.getReservedAmount().signum() != 0) {
            throw new AccountStatusException(AccountStatusException.Code.ACCOUNT_HAS_RESERVATIONS);
        }
        if (account.getBookedBalance().signum() != 0) {
            throw new AccountStatusException(AccountStatusException.Code.ACCOUNT_BALANCE_NOT_ZERO);
        }
        requireClear(pendingOperations.map(check -> check.checkPendingOperations(id)).orElse(ClosureCheckResult.UNAVAILABLE),
                AccountStatusException.Code.ACCOUNT_HAS_PENDING_OPERATIONS);
        requireClear(linkedCards.map(check -> check.checkLinkedCards(id)).orElse(ClosureCheckResult.UNAVAILABLE),
                AccountStatusException.Code.ACCOUNT_HAS_USABLE_CARDS);
        Instant closedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        account.close(agent, closedAt);
        audit.recordStatusChange(ACTION, id, AuditBusinessReason.valueOf(reason.name()));
        return new Response(200, String.join("|", account.getHolderId().toString(), account.getAccountNumber(),
                account.getCurrency().getCurrencyCode(), account.getOpenedAt().toString(), closedAt.toString()));
    }

    private static void requireClear(ClosureCheckResult result, AccountStatusException.Code blocked) {
        if (result == ClosureCheckResult.BLOCKED) {
            throw new AccountStatusException(blocked);
        }
        if (result != ClosureCheckResult.CLEAR) {
            throw new AccountStatusException(AccountStatusException.Code.ACCOUNT_OPERATION_UNAVAILABLE);
        }
    }

    private static ClosedAccount restore(UUID id, UUID agent, Response response) {
        String[] values = response.snapshot().split("\\|", -1);
        if (response.status() != 200 || values.length != 5 || !values[1].matches("CPT-[0-9]{12}")) {
            throw new IllegalStateException("Invalid closure snapshot");
        }
        var account = new AccountView(id, UUID.fromString(values[0]), values[1], Currency.getInstance(values[2]),
                ZERO, ZERO, ZERO, FundingSourceStatus.CLOSED, Instant.parse(values[3]));
        return new ClosedAccount(account, agent, Instant.parse(values[4]));
    }

    private void reject(UUID accountId) {
        if (accountId != null) {
            audit.recordFailedAttempt(ACTION, accountId, null, AuditReasonCode.BUSINESS_RULE_REJECTED);
        }
    }
}
