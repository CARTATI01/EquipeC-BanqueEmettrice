package ma.cartati.issuer.account.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.account.entity.BankAccount;
import ma.cartati.issuer.account.repository.BankAccountRepository;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.funding.enums.FundingSourceStatus;
import ma.cartati.issuer.integration.UserServiceClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class BankAccountConsultationTests {
    private final UUID client = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();
    private final AccountOpeningAccess access = mock(AccountOpeningAccess.class);
    private final BankAccountRepository accounts = mock(BankAccountRepository.class);
    private final AuditEventWriter audit = mock(AuditEventWriter.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final BankAccountConsultation service = new BankAccountConsultation(access, accounts, audit, transactions,
            mock(ma.cartati.issuer.ledger.repository.LedgerEntryRepository.class));
    private final Instant openedAt = Instant.parse("2026-01-01T00:00:00Z");

    @BeforeEach
    void mockTransactions() {
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
    }

    @Test
    void clientListsOnlyTheirOwnAccountsIncludingAnEmptyList() {
        actor("CLIENT", client);
        var firstPage = PageRequest.of(0, 100);
        when(accounts.findByHolderIdOrderByOpenedAtDescIdAsc(client, firstPage)).thenReturn(List.of());
        assertThat(service.getMyAccounts()).isEmpty();
        when(accounts.findByHolderIdOrderByOpenedAtDescIdAsc(client, firstPage)).thenReturn(List.of(account()));
        assertThat(service.getMyAccounts()).singleElement().satisfies(view -> assertThat(view.clientId()).isEqualTo(client));
        verifyNoInteractions(audit);
    }

    @Test
    void readsOwnDetailAndExactBalanceWithoutAudit() {
        actor("CLIENT", client);
        var account = account();
        account.credit(new BigDecimal("10.05"));
        account.reserve(new BigDecimal("2.03"));
        when(accounts.findByIdAndHolderId(id, client)).thenReturn(Optional.of(account));
        assertThat(service.getAccount(id).createdAt()).isEqualTo(openedAt);
        assertThat(service.getBalance(id).availableBalance()).isEqualByComparingTo("8.02");
        assertThat(service.getBalance(id).reservedAmount()).isEqualByComparingTo("2.03");
        verifyNoInteractions(audit);
    }

    @Test
    void missingAndUnownedAccountsUseTheSameAuditedError() {
        actor("CLIENT", client);
        UUID absent = UUID.randomUUID();
        for (UUID target : List.of(id, absent)) {
            assertThatThrownBy(() -> service.getAccount(target)).isInstanceOfSatisfying(
                    BankAccountReadException.class, error -> {
                        assertThat(error.kind()).isEqualTo(BankAccountReadException.Kind.ACCOUNT_NOT_FOUND);
                        assertThat(error.getReason()).isEqualTo("Compte introuvable");
                    });
            verify(accounts).findByIdAndHolderId(target, client);
            verify(audit).recordConsultation(AuditAction.ACCOUNT_VIEW, target, false);
        }
        org.mockito.Mockito.verifyNoMoreInteractions(accounts);
    }

    @Test
    void adminIsDeniedBeforeReadingEvenWhenAuditFails() {
        actor("ADMIN", UUID.randomUUID());
        assertThatThrownBy(() -> service.getBalance(id)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(accounts);
        verify(audit).recordConsultation(AuditAction.ACCOUNT_BALANCE_VIEW, id, false);
    }

    @Test
    void anonymousFailureDoesNotWriteBusinessAudit() {
        assertThatThrownBy(() -> service.getBalance(id)).isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        verifyNoInteractions(accounts, audit);
    }

    @Test
    void agentListsAccountsOfBlockedClientAndMayReceiveAnEmptyList() {
        actor("AGENT", UUID.randomUUID());
        when(access.findTarget(client)).thenReturn(Optional.of(new AccountOpeningAccess.Target("CLIENT", "BLOCKED")));
        when(audit.recordConsultation(AuditAction.ACCOUNT_LIST_VIEW, client, true)).thenReturn(true);
        assertThat(service.getClientAccounts(client)).isEmpty();
        when(accounts.findByHolderIdOrderByOpenedAtDescIdAsc(client, PageRequest.of(0, 100)))
                .thenReturn(List.of(account()));
        assertThat(service.getClientAccounts(client)).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "AGENT"})
    void missingOrNonClientTargetHasSameNotFoundResult(String role) {
        actor("AGENT", UUID.randomUUID());
        assertThatThrownBy(() -> service.getClientAccounts(client)).isInstanceOf(NoSuchElementException.class)
                .hasMessage("Client introuvable");
        when(access.findTarget(client)).thenReturn(Optional.of(new AccountOpeningAccess.Target(role, "ACTIVE")));
        assertThatThrownBy(() -> service.getClientAccounts(client)).isInstanceOf(NoSuchElementException.class)
                .hasMessage("Client introuvable");
        verifyNoInteractions(accounts);
    }

    @Test
    void propagatesExistingUserServiceAvailabilityFailure() throws Exception {
        actor("AGENT", UUID.randomUUID());
        var constructor = UserServiceClient.Failure.class.getDeclaredConstructor(org.springframework.http.HttpStatus.class);
        constructor.setAccessible(true);
        var unavailable = constructor.newInstance(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);
        when(access.findTarget(client)).thenThrow(unavailable);
        assertThatThrownBy(() -> service.getClientAccounts(client)).isSameAs(unavailable);
        verifyNoInteractions(accounts, audit);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACTIVE", "BLOCKED", "CLOSED"})
    void agentReadsAnyAccountStatusAndAuditsBothProjections(String status) {
        actor("AGENT", UUID.randomUUID());
        var account = account();
        if (status.equals("BLOCKED")) {
            account.block();
        }
        if (status.equals("CLOSED")) {
            account.close(UUID.randomUUID(), openedAt);
        }
        when(accounts.findById(id)).thenReturn(Optional.of(account));
        when(audit.recordConsultation(AuditAction.ACCOUNT_VIEW, id, true)).thenReturn(true);
        when(audit.recordConsultation(AuditAction.ACCOUNT_BALANCE_VIEW, id, true)).thenReturn(true);
        assertThat(service.getAccount(id).status()).isEqualTo(FundingSourceStatus.valueOf(status));
        assertThat(service.getBalance(id).bookedBalance()).isZero();
        verify(audit).recordConsultation(AuditAction.ACCOUNT_VIEW, id, true);
        verify(audit).recordConsultation(AuditAction.ACCOUNT_BALANCE_VIEW, id, true);
    }

    @Test
    void mandatoryAuditFailurePreventsReturningTheBalance() {
        actor("AGENT", UUID.randomUUID());
        when(accounts.findById(id)).thenReturn(Optional.of(account()));
        assertThatThrownBy(() -> service.getBalance(id)).isInstanceOfSatisfying(
                BankAccountReadException.class, error -> {
                    assertThat(error.kind()).isEqualTo(BankAccountReadException.Kind.ACCOUNT_READ_UNAVAILABLE);
                    assertThat(error.getStatusCode().value()).isEqualTo(503);
                    assertThat(error.getCause()).isNull();
                });
    }

    private void actor(String role, UUID actorId) {
        when(access.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(actorId, role)));
    }

    private BankAccount account() {
        var account = new BankAccount(client, "CPT-000000000001", UUID.randomUUID(), openedAt);
        ReflectionTestUtils.setField(account, "id", id);
        return account;
    }
}
