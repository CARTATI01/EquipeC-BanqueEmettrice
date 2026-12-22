package ma.cartati.issuer.account.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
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
import ma.cartati.issuer.account.enums.AccountBlockReason;
import ma.cartati.issuer.account.enums.AccountUnblockReason;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.audit.enums.AuditBusinessReason;
import ma.cartati.issuer.audit.enums.AuditReasonCode;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.funding.entity.FundingSource;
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

class BankAccountStatusOperationsTests {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final String KEY = "status-test-key-1";
    private final UUID agent = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();
    private final AccountOpeningAccess access = mock(AccountOpeningAccess.class);
    private final FundingSourceRepository sources = mock(FundingSourceRepository.class);
    private final IdempotencyService idempotency = mock(IdempotencyService.class);
    private final AuditEventWriter audit = mock(AuditEventWriter.class);
    private final BankAccountStatusOperations operations = new BankAccountStatusOperations(
            access, sources, idempotency, audit, Clock.fixed(NOW, ZoneOffset.UTC));
    private final BankAccount account = new BankAccount(UUID.randomUUID(), "CPT-000000000001", agent, NOW);

    @BeforeEach
    void agent() {
        when(access.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(agent, "AGENT")));
    }

    @Test
    void blockAndUnblockKeepBalancesAndRecordControlledReasons() {
        firstExecution();
        account.credit(new BigDecimal("20.50"));
        account.reserve(new BigDecimal("10.25"));
        assertThat(block().status()).isEqualTo(FundingSourceStatus.BLOCKED);
        assertThat(operations.unblock(id, AccountUnblockReason.REVIEW_COMPLETED, KEY).status())
                .isEqualTo(FundingSourceStatus.ACTIVE);
        assertThat(account.getBookedBalance()).isEqualByComparingTo("20.50");
        assertThat(account.getReservedAmount()).isEqualByComparingTo("10.25");
        verify(audit).recordStatusChange(AuditAction.ACCOUNT_BLOCKING, id, AuditBusinessReason.OPERATIONAL_REVIEW);
        verify(audit).recordStatusChange(AuditAction.ACCOUNT_UNBLOCKING, id, AuditBusinessReason.REVIEW_COMPLETED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CLIENT", "ADMIN"})
    void rejectsOtherRolesBeforeLookingUpAccountOrSnapshot(String role) {
        when(access.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(agent, role)));
        assertThatThrownBy(this::block).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(sources, idempotency);
        verify(audit).recordFailedAttempt(AuditAction.ACCOUNT_BLOCKING, id, null, AuditReasonCode.BUSINESS_RULE_REJECTED);
    }

    @Test
    void unauthenticatedCallerCannotAuditOrReplay() {
        when(access.authenticatedActor()).thenReturn(Optional.empty());
        assertThatThrownBy(this::block).isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        verifyNoInteractions(sources, idempotency, audit);
    }

    @Test
    void rejectsMissingReasonBeforeLookingUpAccount() {
        assertThatThrownBy(() -> operations.block(id, null, KEY)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> operations.unblock(id, null, KEY)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(sources, idempotency);
    }

    @Test
    void absentAndNonAccountSourcesUseTheExistingNotFoundError() {
        firstExecution();
        when(sources.findByIdForUpdate(id)).thenReturn(Optional.empty(), Optional.of(mock(FundingSource.class)));
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(this::block).isInstanceOfSatisfying(BankAccountReadException.class,
                    failure -> assertThat(failure.kind()).isEqualTo(BankAccountReadException.Kind.ACCOUNT_NOT_FOUND));
        }
    }

    @Test
    void differentIntentsAgainstUnchangedOrClosedStatusAreRejected() {
        firstExecution();
        assertThatThrownBy(() -> operations.unblock(id, AccountUnblockReason.REVIEW_COMPLETED, KEY))
                .isInstanceOfSatisfying(AccountStatusException.class,
                        error -> assertThat(error.code()).isEqualTo(AccountStatusException.Code.ACCOUNT_ALREADY_ACTIVE));
        account.block();
        assertThatThrownBy(this::block).isInstanceOfSatisfying(AccountStatusException.class,
                error -> assertThat(error.code()).isEqualTo(AccountStatusException.Code.ACCOUNT_ALREADY_BLOCKED));
        account.unblock();
        account.close(agent, NOW);
        assertThatThrownBy(this::block).isInstanceOfSatisfying(AccountStatusException.class,
                error -> assertThat(error.code()).isEqualTo(AccountStatusException.Code.ACCOUNT_CLOSED));
    }

    @Test
    void historicReplayDoesNotLoadOrAuditTheAccountAgain() {
        when(idempotency.executeReadCommitted(any(), any())).thenReturn(new Response(200, "BLOCKED"));
        assertThat(block().status()).isEqualTo(FundingSourceStatus.BLOCKED);
        verifyNoInteractions(sources, audit);
    }

    @Test
    void hidesTechnicalFailuresAndAuditsTheFailedAttempt() {
        firstExecution();
        doThrow(new IllegalStateException("sensitive-details")).when(audit)
                .recordStatusChange(AuditAction.ACCOUNT_BLOCKING, id, AuditBusinessReason.OPERATIONAL_REVIEW);
        assertThatThrownBy(this::block).isInstanceOfSatisfying(AccountStatusException.class, error -> {
            assertThat(error.code()).isEqualTo(AccountStatusException.Code.ACCOUNT_OPERATION_UNAVAILABLE);
            assertThat(error.getCause()).isNull();
            assertThat(error.getMessage()).doesNotContain("sensitive-details");
        });
        verify(audit).recordFailedAttempt(AuditAction.ACCOUNT_BLOCKING, id, null, AuditReasonCode.TECHNICAL_FAILURE);
    }

    private AccountStatusChange block() {
        return operations.block(id, AccountBlockReason.OPERATIONAL_REVIEW, KEY);
    }

    private void firstExecution() {
        when(sources.findByIdForUpdate(id)).thenReturn(Optional.of(account));
        when(idempotency.executeReadCommitted(any(), any())).thenAnswer(call -> call.<Supplier<Response>>getArgument(1).get());
    }
}
