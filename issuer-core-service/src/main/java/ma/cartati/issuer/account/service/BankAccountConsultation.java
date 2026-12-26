package ma.cartati.issuer.account.service;

import jakarta.persistence.PersistenceException;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import ma.cartati.issuer.account.entity.BankAccount;
import ma.cartati.issuer.account.repository.BankAccountRepository;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.integration.UserServiceClient;
import ma.cartati.issuer.ledger.entity.LedgerEntry;
import ma.cartati.issuer.ledger.repository.LedgerEntryRepository;
import org.springframework.data.domain.Page;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Component
public class BankAccountConsultation {
    private static final int PAGE_SIZE = 100;

    private final AccountOpeningAccess access;
    private final BankAccountRepository accounts;
    private final AuditEventWriter audit;
    private final LedgerEntryRepository ledger;
    private final TransactionTemplate reads;

    public BankAccountConsultation(AccountOpeningAccess access, BankAccountRepository accounts, AuditEventWriter audit,
                            PlatformTransactionManager transactions, LedgerEntryRepository ledger) {
        this.access = access;
        this.accounts = accounts;
        this.audit = audit;
        this.ledger = ledger;
        this.reads = new TransactionTemplate(transactions);
        reads.setReadOnly(true);
        reads.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    List<AccountView> getMyAccounts() {
        var actor = requireActor();
        requireRole("CLIENT".equals(actor.role()), AuditAction.ACCOUNT_LIST_VIEW, actor.id());
        return read(() -> readAccounts(actor.id()));
    }

    List<AccountView> getClientAccounts(UUID clientId) {
        var actor = requireActor();
        Objects.requireNonNull(clientId, "clientId");
        requireRole("AGENT".equals(actor.role()), AuditAction.ACCOUNT_LIST_VIEW, clientId);
        var target = findClientTarget(clientId);
        if (target.isEmpty()) {
            audit.recordConsultation(AuditAction.ACCOUNT_LIST_VIEW, clientId, false);
            throw new NoSuchElementException("Client introuvable");
        }
        var result = read(() -> readAccounts(clientId));
        requireAudit(AuditAction.ACCOUNT_LIST_VIEW, clientId);
        return result;
    }

    private Optional<AccountOpeningAccess.Target> findClientTarget(UUID id) {
        try {
            return access.findTarget(id).filter(user -> "CLIENT".equals(user.role()));
        } catch (UserServiceClient.Failure failure) {
            if (failure.status() == HttpStatus.FORBIDDEN) {
                audit.recordConsultation(AuditAction.ACCOUNT_LIST_VIEW, id, false);
            }
            throw failure;
        }
    }

    AccountView getAccount(UUID id) {
        return getById(id, AuditAction.ACCOUNT_VIEW, BankAccountConsultation::accountView);
    }

    BalanceView getBalance(UUID id) {
        return getById(id, AuditAction.ACCOUNT_BALANCE_VIEW, account -> new BalanceView(account.getId(),
                account.getBookedBalance(), account.getReservedAmount(), account.getAvailableBalance(),
                account.getCurrency()));
    }

    Page<LedgerEntry> getOperations(UUID id, int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new IllegalArgumentException("Invalid operations pagination");
        }
        return getById(id, AuditAction.ACCOUNT_OPERATIONS_VIEW,
                account -> ledger.findHistory(account.getId(), PageRequest.of(page, size)));
    }

    private <T> T getById(UUID id, AuditAction action, Function<BankAccount, T> project) {
        var actor = requireActor();
        Objects.requireNonNull(id, "accountId");
        boolean agent = "AGENT".equals(actor.role());
        requireRole(agent || "CLIENT".equals(actor.role()), action, id);
        var result = read(() -> (agent ? accounts.findById(id) : accounts.findByIdAndHolderId(id, actor.id()))
                .map(project));
        if (result.isEmpty()) {
            audit.recordConsultation(action, id, false);
            throw new BankAccountReadException(BankAccountReadException.Kind.ACCOUNT_NOT_FOUND);
        }
        if (agent) {
            requireAudit(action, id);
        }
        return result.orElseThrow();
    }

    private List<AccountView> readAccounts(UUID holderId) {
        var result = new ArrayList<AccountView>();
        for (var page = PageRequest.of(0, PAGE_SIZE); ; page = page.next()) {
            var accountsPage = accounts.findByHolderIdOrderByOpenedAtDescIdAsc(holderId, page);
            accountsPage.stream().map(BankAccountConsultation::accountView).forEach(result::add);
            if (accountsPage.size() < PAGE_SIZE) {
                return List.copyOf(result);
            }
        }
    }

    private static AccountView accountView(BankAccount account) {
        return new AccountView(account.getId(), account.getHolderId(), account.getAccountNumber(), account.getCurrency(),
                account.getBookedBalance(), account.getReservedAmount(), account.getAvailableBalance(),
                account.getStatus(), account.getOpenedAt());
    }

    private AccountOpeningAccess.Actor requireActor() {
        return access.authenticatedActor().orElseThrow(
                () -> new AuthenticationCredentialsNotFoundException("Authentification requise"));
    }

    private void requireRole(boolean allowed, AuditAction action, UUID targetId) {
        if (!allowed) {
            audit.recordConsultation(action, targetId, false);
            throw new AccessDeniedException("Consultation bancaire non autorisée");
        }
    }

    private void requireAudit(AuditAction action, UUID targetId) {
        if (!audit.recordConsultation(action, targetId, true)) {
            throw new BankAccountReadException(BankAccountReadException.Kind.ACCOUNT_READ_UNAVAILABLE);
        }
    }

    private <T> T read(Supplier<T> read) {
        try {
            return reads.execute(status -> read.get());
        } catch (DataAccessException | TransactionException | PersistenceException failure) {
            throw new BankAccountReadException(BankAccountReadException.Kind.ACCOUNT_READ_UNAVAILABLE);
        }
    }
}
