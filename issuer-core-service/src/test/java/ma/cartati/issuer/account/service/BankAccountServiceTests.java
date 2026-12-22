package ma.cartati.issuer.account.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import ma.cartati.issuer.account.repository.BankAccountNumberGenerator;
import ma.cartati.issuer.account.repository.BankAccountRepository;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.audit.enums.AuditReasonCode;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Response;
import ma.cartati.issuer.identity.entity.IdentityVerification;
import ma.cartati.issuer.identity.repository.IdentityVerificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;

class BankAccountServiceTests {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final String KEY = "test-opening-key";
    private final UUID agent = UUID.randomUUID();
    private final UUID client = UUID.randomUUID();
    private final AccountOpeningAccess access = mock(AccountOpeningAccess.class);
    private final IdentityVerificationRepository identities = mock(IdentityVerificationRepository.class);
    private final BankAccountRepository accounts = mock(BankAccountRepository.class);
    private final BankAccountNumberGenerator numbers = mock(BankAccountNumberGenerator.class);
    private final IdempotencyService idempotency = mock(IdempotencyService.class);
    private final AuditEventWriter audit = mock(AuditEventWriter.class);
    private final BankAccountService service = new BankAccountService(access, identities, accounts, numbers,
            idempotency, audit, Clock.fixed(NOW, ZoneOffset.UTC), mock(BankAccountConsultation.class),
            mock(BankAccountStatusOperations.class), mock(BankAccountClosure.class));

    @BeforeEach
    void authenticateAgent() {
        when(access.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(agent, "AGENT")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"CLIENT", "ADMIN"})
    void refusesOtherRolesBeforeIdempotencyLookup(String role) {
        when(access.authenticatedActor()).thenReturn(Optional.of(new AccountOpeningAccess.Actor(agent, role)));
        assertThatThrownBy(() -> service.openAccount(client, KEY)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(idempotency, identities, accounts, numbers);
    }

    @Test
    void refusesAnUnauthenticatedCaller() {
        when(access.authenticatedActor()).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.openAccount(client, KEY))
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        verifyNoInteractions(audit, idempotency, identities, accounts, numbers);
    }

    @Test
    void refusesMissingWrongRoleAndInactiveClients() {
        assertRefusal(BankAccountService.Refusal.CLIENT_NOT_FOUND);
        when(access.findTarget(client)).thenReturn(Optional.of(new AccountOpeningAccess.Target("AGENT", "ACTIVE")));
        assertRefusal(BankAccountService.Refusal.TARGET_NOT_CLIENT);
        when(access.findTarget(client)).thenReturn(Optional.of(new AccountOpeningAccess.Target("CLIENT", "BLOCKED")));
        assertRefusal(BankAccountService.Refusal.CLIENT_NOT_ACTIVE);
        verifyNoInteractions(identities, accounts, numbers);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "UNKNOWN")
    void failsClosedWhenTheRemoteStatusCannotBeInterpreted(String status) {
        when(access.findTarget(client)).thenReturn(Optional.of(new AccountOpeningAccess.Target("CLIENT", status)));
        assertThatThrownBy(() -> service.openAccount(client, KEY)).isInstanceOf(IllegalStateException.class);
        verify(audit).recordFailedAttempt(AuditAction.ACCOUNT_OPENING, client, null, AuditReasonCode.TECHNICAL_FAILURE);
        verifyNoInteractions(identities, accounts, numbers);
    }

    @Test
    void preservesRemoteFailureAndAuditsIt() {
        var failure = new IllegalStateException("Simulated User Service unavailable");
        when(access.findTarget(client)).thenThrow(failure);
        assertThatThrownBy(() -> service.openAccount(client, KEY)).isSameAs(failure);
        verify(audit).recordFailedAttempt(AuditAction.ACCOUNT_OPENING, client, null, AuditReasonCode.TECHNICAL_FAILURE);
        verifyNoInteractions(identities, accounts, numbers);
    }

    @Test
    void refusesMissingUnverifiedAndRejectedIdentity() {
        when(access.findTarget(client)).thenReturn(Optional.of(new AccountOpeningAccess.Target("CLIENT", "ACTIVE")));
        when(idempotency.execute(any(), any())).thenAnswer(call -> call.<Supplier<Response>>getArgument(1).get());
        assertRefusal(BankAccountService.Refusal.IDENTITY_NOT_VERIFIED);
        var identity = new IdentityVerification(client);
        when(identities.findByClientId(client)).thenReturn(Optional.of(identity));
        assertRefusal(BankAccountService.Refusal.IDENTITY_NOT_VERIFIED);
        identity.reject(agent, NOW);
        assertRefusal(BankAccountService.Refusal.IDENTITY_NOT_VERIFIED);
        verifyNoInteractions(accounts, numbers);
    }

    @Test
    void rechecksForAConcurrentSuccessBeforeAuditingAnEligibilityRefusal() {
        UUID account = UUID.randomUUID();
        when(idempotency.replay(any())).thenReturn(Optional.empty(), Optional.of(
                new Response(201, account + "|CPT-000000000001|" + NOW)));
        when(access.findTarget(client)).thenReturn(Optional.of(new AccountOpeningAccess.Target("CLIENT", "BLOCKED")));
        assertThat(service.openAccount(client, KEY).id()).isEqualTo(account);
        verifyNoInteractions(audit, identities, accounts, numbers);
    }

    private void assertRefusal(BankAccountService.Refusal reason) {
        assertThatThrownBy(() -> service.openAccount(client, KEY))
                .isInstanceOfSatisfying(BankAccountService.OpeningRejected.class,
                        refusal -> assertThat(refusal.reason()).isEqualTo(reason));
    }
}
