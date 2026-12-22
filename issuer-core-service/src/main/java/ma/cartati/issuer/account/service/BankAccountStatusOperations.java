package ma.cartati.issuer.account.service;

import java.time.Clock;
import java.util.UUID;
import ma.cartati.issuer.account.entity.BankAccount;
import ma.cartati.issuer.account.enums.AccountBlockReason;
import ma.cartati.issuer.account.enums.AccountUnblockReason;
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
public class BankAccountStatusOperations {
    private final AccountOpeningAccess access;
    private final FundingSourceRepository fundingSources;
    private final IdempotencyService idempotency;
    private final AuditEventWriter audit;
    private final Clock clock;

    public BankAccountStatusOperations(AccountOpeningAccess access, FundingSourceRepository fundingSources,
                                       IdempotencyService idempotency, AuditEventWriter audit,
                                       @Qualifier("bankAccountClock") Clock clock) {
        this.access = access;
        this.fundingSources = fundingSources;
        this.idempotency = idempotency;
        this.audit = audit;
        this.clock = clock;
    }

    AccountStatusChange block(UUID id, AccountBlockReason reason, String key) {
        return change(id, reason, key, AuditAction.ACCOUNT_BLOCKING);
    }

    AccountStatusChange unblock(UUID id, AccountUnblockReason reason, String key) {
        return change(id, reason, key, AuditAction.ACCOUNT_UNBLOCKING);
    }

    private AccountStatusChange change(UUID id, Enum<?> reason, String key, AuditAction action) {
        var actor = access.authenticatedActor().orElseThrow(
                () -> new AuthenticationCredentialsNotFoundException("Authentification requise"));
        if (!"AGENT".equals(actor.role())) {
            reject(action, id);
            throw new AccessDeniedException("Opération réservée aux agents");
        }
        if (id == null || reason == null || key == null || key.length() < 16 || key.length() > 128) {
            reject(action, id);
            throw new IllegalArgumentException("Demande invalide");
        }
        var businessReason = AuditBusinessReason.valueOf(reason.name());
        var request = new Request(actor.id().toString(), "BANK_" + action.name(), id.toString(), key,
                "action=" + action.name() + "|accountId=" + id + "|reason=" + reason.name(), clock.instant());
        try {
            Response response = execute(request, id, action, businessReason);
            var expected = action == AuditAction.ACCOUNT_BLOCKING ? FundingSourceStatus.BLOCKED : FundingSourceStatus.ACTIVE;
            if (response.status() != 200 || !expected.name().equals(response.snapshot())) {
                throw new IllegalStateException("Invalid account status snapshot");
            }
            return new AccountStatusChange(id, expected);
        } catch (BankAccountReadException | AccountStatusException | IdempotencyConflictException refusal) {
            reject(action, id);
            throw refusal;
        } catch (RuntimeException failure) {
            audit.recordFailedAttempt(action, id, null, AuditReasonCode.TECHNICAL_FAILURE);
            throw new AccountStatusException(AccountStatusException.Code.ACCOUNT_OPERATION_UNAVAILABLE);
        }
    }

    private Response execute(Request request, UUID id, AuditAction action, AuditBusinessReason reason) {
        try {
            return idempotency.executeReadCommitted(request, () -> transition(id, action, reason));
        } catch (AccountStatusException conflict) {
            // A same-key winner may have changed the status while this transaction waited for the root lock.
            return idempotency.replay(request).orElseThrow(() -> conflict);
        }
    }

    private Response transition(UUID id, AuditAction action, AuditBusinessReason reason) {
        var source = fundingSources.findByIdForUpdate(id).orElse(null);
        if (!(source instanceof BankAccount account)) {
            throw new BankAccountReadException(BankAccountReadException.Kind.ACCOUNT_NOT_FOUND);
        }
        try {
            if (action == AuditAction.ACCOUNT_BLOCKING) {
                account.block();
            } else {
                account.unblock();
            }
        } catch (IllegalStateException invalidTransition) {
            throw new AccountStatusException(switch (account.getStatus()) {
                case ACTIVE -> AccountStatusException.Code.ACCOUNT_ALREADY_ACTIVE;
                case BLOCKED -> AccountStatusException.Code.ACCOUNT_ALREADY_BLOCKED;
                case CLOSED -> AccountStatusException.Code.ACCOUNT_CLOSED;
            });
        }
        audit.recordStatusChange(action, id, reason);
        return new Response(200, account.getStatus().name());
    }

    private void reject(AuditAction action, UUID id) {
        if (id != null) {
            audit.recordFailedAttempt(action, id, null, AuditReasonCode.BUSINESS_RULE_REJECTED);
        }
    }
}
