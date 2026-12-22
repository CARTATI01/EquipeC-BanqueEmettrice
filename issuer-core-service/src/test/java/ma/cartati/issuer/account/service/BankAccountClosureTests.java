package ma.cartati.issuer.account.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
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
import ma.cartati.issuer.idempotency.service.IdempotencyService.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;

class BankAccountClosureTests {
    private static final Instant OPENED = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant CLOSED = OPENED.plusSeconds(1);
    private static final String KEY = "closure-test-key-1";
    private final UUID id = UUID.randomUUID();
    private final UUID agent = UUID.randomUUID();
    private final UUID holder = UUID.randomUUID();
    private final BankAccount account = new BankAccount(holder, "CPT-000000000001", UUID.randomUUID(), OPENED);
    private final AccountOpeningAccess access = mock(AccountOpeningAccess.class);
    private final FundingSourceRepository sources = mock(FundingSourceRepository.class);
    private final IdempotencyService idempotency = mock(IdempotencyService.class);
    private final AuditEventWriter audit = mock(AuditEventWriter.class);
    private final PendingOperationClosureCheck pending = mock(PendingOperationClosureCheck.class);
    private final LinkedCardClosureCheck cards = mock(LinkedCardClosureCheck.class);
    private final BankAccountClosure closure = new BankAccountClosure(access, sources, idempotency, audit,
            Optional.of(pending), Optional.of(cards), Clock.fixed(CLOSED, ZoneOffset.UTC));

    @BeforeEach
    void authenticate() {
        when(access.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(agent, "AGENT")));
    }

    @Test
    void closesWithAgentAndClockAndPreservesAccountAndMoney() {
        firstExecution();
        var closed = close();
        assertThat(closed.closedBy()).isEqualTo(agent);
        assertThat(closed.closedAt()).isEqualTo(CLOSED);
        assertThat(account.getClosedBy()).isEqualTo(agent);
        assertThat(account.getClosedAt()).isEqualTo(CLOSED);
        assertThat(closed.account().accountNumber()).isEqualTo(account.getAccountNumber());
        assertThat(closed.account().clientId()).isEqualTo(holder);
        assertThat(closed.account().status()).isEqualTo(FundingSourceStatus.CLOSED);
        assertThat(account.getBookedBalance()).isZero();
        assertThat(account.getReservedAmount()).isZero();
        verify(audit).recordStatusChange(AuditAction.ACCOUNT_CLOSURE, id, AuditBusinessReason.CUSTOMER_REQUEST);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CLIENT", "ADMIN"})
    void refusesRoleBeforeLookup(String role) {
        when(access.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(agent, role)));
        assertThatThrownBy(this::close).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(sources, idempotency, pending, cards);
        verify(audit).recordFailedAttempt(AuditAction.ACCOUNT_CLOSURE, id, null, AuditReasonCode.BUSINESS_RULE_REJECTED);
    }

    @Test
    void refusesAnonymousAndMissingReasonBeforeLookup() {
        assertThatThrownBy(() -> closure.close(id, null, KEY)).isInstanceOf(IllegalArgumentException.class);
        when(access.authenticatedActor()).thenReturn(Optional.empty());
        assertThatThrownBy(this::close).isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        verifyNoInteractions(sources, idempotency, pending, cards);
    }

    @Test
    void refusesMissingBlockedAndClosedAccounts() {
        firstExecution();
        when(sources.findByIdForUpdate(id)).thenReturn(Optional.empty());
        assertThatThrownBy(this::close).isInstanceOf(BankAccountReadException.class);
        when(sources.findByIdForUpdate(id)).thenReturn(Optional.of(account));
        account.block();
        refusal(AccountStatusException.Code.ACCOUNT_BLOCKED);
        account.unblock();
        account.close(agent, CLOSED);
        refusal(AccountStatusException.Code.ACCOUNT_CLOSED);
    }

    @Test
    void reservedFundsTakePriorityOverPositiveBookedBalance() {
        firstExecution();
        account.credit(BigDecimal.TEN);
        refusal(AccountStatusException.Code.ACCOUNT_BALANCE_NOT_ZERO);
        account.reserve(BigDecimal.ONE);
        refusal(AccountStatusException.Code.ACCOUNT_HAS_RESERVATIONS);
        assertThat(account.getBookedBalance()).isEqualByComparingTo("10");
        assertThat(account.getReservedAmount()).isEqualByComparingTo("1");
    }

    @Test
    void refusesPendingOperationsAndBlockingCards() {
        firstExecution();
        when(pending.checkPendingOperations(id)).thenReturn(ClosureCheckResult.BLOCKED);
        refusal(AccountStatusException.Code.ACCOUNT_HAS_PENDING_OPERATIONS);
        when(pending.checkPendingOperations(id)).thenReturn(ClosureCheckResult.CLEAR);
        when(cards.checkLinkedCards(id)).thenReturn(ClosureCheckResult.BLOCKED);
        refusal(AccountStatusException.Code.ACCOUNT_HAS_USABLE_CARDS);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void failsClosedIfEitherCheckIsUnavailable(boolean operationsUnavailable) {
        firstExecution();
        if (operationsUnavailable) {
            when(pending.checkPendingOperations(id)).thenReturn(ClosureCheckResult.UNAVAILABLE);
        } else {
            when(cards.checkLinkedCards(id)).thenReturn(ClosureCheckResult.UNAVAILABLE);
        }
        refusal(AccountStatusException.Code.ACCOUNT_OPERATION_UNAVAILABLE);
        assertThat(account.isActive()).isTrue();
        assertThat(account.getClosedAt()).isNull();
        verify(audit).recordFailedAttempt(AuditAction.ACCOUNT_CLOSURE, id, null, AuditReasonCode.TECHNICAL_FAILURE);
    }

    @Test
    void replaysHistoricalClosureWithoutChecksOrAnotherAudit() {
        when(idempotency.executeReadCommitted(any(), any())).thenReturn(new Response(200,
                holder + "|CPT-000000000001|MAD|" + OPENED + "|" + CLOSED));
        assertThat(close().closedAt()).isEqualTo(CLOSED);
        verifyNoInteractions(pending, cards, sources, audit);
    }

    private void firstExecution() {
        when(sources.findByIdForUpdate(id)).thenReturn(Optional.of(account));
        when(pending.checkPendingOperations(id)).thenReturn(ClosureCheckResult.CLEAR);
        when(cards.checkLinkedCards(id)).thenReturn(ClosureCheckResult.CLEAR);
        when(idempotency.executeReadCommitted(any(), any())).thenAnswer(call -> call.<Supplier<Response>>getArgument(1).get());
    }

    private ClosedAccount close() {
        return closure.close(id, AccountClosureReason.CUSTOMER_REQUEST, KEY);
    }

    private void refusal(AccountStatusException.Code code) {
        assertThatThrownBy(this::close).isInstanceOfSatisfying(AccountStatusException.class,
                failure -> assertThat(failure.code()).isEqualTo(code));
    }
}
