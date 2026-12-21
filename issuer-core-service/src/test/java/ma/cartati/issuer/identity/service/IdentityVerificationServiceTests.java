package ma.cartati.issuer.identity.service;

import static ma.cartati.issuer.identity.enums.IdentityStatus.REJECTED;
import static ma.cartati.issuer.identity.enums.IdentityStatus.UNVERIFIED;
import static ma.cartati.issuer.identity.enums.IdentityStatus.VERIFIED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.identity.entity.IdentityVerification;
import ma.cartati.issuer.identity.repository.IdentityVerificationRepository;
import ma.cartati.issuer.identity.service.AuthenticatedIdentityContext.Actor;
import ma.cartati.issuer.identity.service.IdentityVerificationService.DecisionConflictException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;

class IdentityVerificationServiceTests {

    private static final String KEY = "identity-test-key";
    private static final Instant NOW = Instant.parse("2026-12-20T12:00:00Z");
    private final UUID client = UUID.randomUUID();
    private final UUID agent = UUID.randomUUID();
    private final AuthenticatedIdentityContext authentication = mock(AuthenticatedIdentityContext.class);
    private final IdentityUserDirectory users = mock(IdentityUserDirectory.class);
    private final IdentityVerificationRepository repository = mock(IdentityVerificationRepository.class);
    private final IdempotencyService idempotency = mock(IdempotencyService.class);
    private final IdentityVerificationService service = new IdentityVerificationService(
            authentication, users, repository, new IdentityVerificationDecisionWriter(repository),
            idempotency, Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void authenticateAgent() {
        doAnswer(invocation -> invocation.<Supplier<IdempotencyService.Response>>getArgument(1).get())
                .when(idempotency).execute(any(), any());
        when(authentication.currentActor()).thenReturn(Optional.of(new Actor(agent, "AGENT")));
    }

    @Test
    void consultsTheStoredStatusOfAnExistingClient() {
        existingClient();
        IdentityVerification verification = new IdentityVerification(client);
        verification.approve(agent, NOW);
        when(repository.findByClientId(client)).thenReturn(Optional.of(verification));

        assertThat(service.consult(client)).isEqualTo(new IdentityVerificationService.Result(client, VERIFIED));
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void consultsAnUnverifiedClientWithoutCreatingARow() {
        existingClient();
        when(repository.findByClientId(client)).thenReturn(Optional.empty());

        assertThat(service.consult(client)).isEqualTo(new IdentityVerificationService.Result(client, UNVERIFIED));
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void rejectsAnUnknownClientForBothOperations() {
        when(users.findRoleById(client)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.consult(client)).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.decide(client, VERIFIED, KEY)).isInstanceOf(NoSuchElementException.class);
        verifyNoInteractions(repository);
    }

    @Test
    void rejectsAnExistingUserWhoIsNotAClient() {
        when(users.findRoleById(client)).thenReturn(Optional.of("AGENT"));

        assertThatThrownBy(() -> service.consult(client)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.decide(client, VERIFIED, KEY)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(repository);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "CLIENT"})
    void rejectsRolesOtherThanAgentBeforeLookingUpTheClient(String role) {
        when(authentication.currentActor()).thenReturn(Optional.of(new Actor(agent, role)));

        assertThatThrownBy(() -> service.consult(client)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.decide(client, REJECTED, KEY)).isInstanceOf(SecurityException.class);
        verifyNoInteractions(users, repository);
    }

    @Test
    void rejectsAnUnauthenticatedCaller() {
        when(authentication.currentActor()).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.consult(client)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.decide(client, VERIFIED, KEY)).isInstanceOf(SecurityException.class);
        verifyNoInteractions(users, repository);
    }

    @Test
    void approvesAndStoresTheTrustedAgentAndClock() {
        existingClient();
        when(repository.findByClientId(client)).thenReturn(Optional.empty());

        assertThat(service.decide(client, VERIFIED, KEY)).isEqualTo(new IdentityVerificationService.Result(client, VERIFIED));

        ArgumentCaptor<IdentityVerification> row = ArgumentCaptor.forClass(IdentityVerification.class);
        verify(repository).saveAndFlush(row.capture());
        assertThat(row.getValue().getClientId()).isEqualTo(client);
        assertThat(row.getValue().getStatus()).isEqualTo(VERIFIED);
        assertThat(row.getValue().getVerifiedBy()).isEqualTo(agent);
        assertThat(row.getValue().getDecidedAt()).isEqualTo(NOW);
    }

    @Test
    void rejectsAndRecordsTheDecision() {
        existingClient();
        IdentityVerification verification = new IdentityVerification(client);
        when(repository.findByClientId(client)).thenReturn(Optional.of(verification));

        assertThat(service.decide(client, REJECTED, KEY).status()).isEqualTo(REJECTED);
        assertThat(verification.getStatus()).isEqualTo(REJECTED);
        assertThat(verification.getVerifiedBy()).isEqualTo(agent);
        assertThat(verification.getDecidedAt()).isEqualTo(NOW);
        verify(repository).saveAndFlush(verification);
    }

    @Test
    void canApproveAfterRejection() {
        existingClient();
        IdentityVerification verification = new IdentityVerification(client);
        verification.reject(UUID.randomUUID(), NOW.minusSeconds(60));
        when(repository.findByClientId(client)).thenReturn(Optional.of(verification));

        assertThat(service.decide(client, VERIFIED, KEY).status()).isEqualTo(VERIFIED);
        assertThat(verification.getVerifiedBy()).isEqualTo(agent);
        assertThat(verification.getDecidedAt()).isEqualTo(NOW);
        verify(repository).saveAndFlush(verification);
    }

    @Test
    void refusesToRejectAnAlreadyVerifiedClient() {
        existingClient();
        IdentityVerification verification = new IdentityVerification(client);
        verification.approve(agent, NOW);
        when(repository.findByClientId(client)).thenReturn(Optional.of(verification));

        assertThatThrownBy(() -> service.decide(client, REJECTED, KEY)).isInstanceOf(IllegalStateException.class);
        assertThat(verification.isVerified()).isTrue();
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void refusesUnverifiedAsADecision() {
        assertThatThrownBy(() -> service.decide(client, UNVERIFIED, KEY)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(users, repository);
    }

    @Test
    void reportsAnOptimisticConflictWithoutRetrying() {
        existingClient();
        when(repository.findByClientId(client)).thenReturn(Optional.of(new IdentityVerification(client)));
        OptimisticLockingFailureException conflict = new OptimisticLockingFailureException("stale version");
        when(repository.saveAndFlush(any())).thenThrow(conflict);

        assertThatThrownBy(() -> service.decide(client, VERIFIED, KEY))
                .isInstanceOf(DecisionConflictException.class)
                .hasCause(conflict);
        verify(repository).findByClientId(client);
        verify(repository).saveAndFlush(any());
    }

    @Test
    void preservesOtherIntegrityErrors() {
        existingClient();
        when(repository.findByClientId(client)).thenReturn(Optional.empty());
        DataIntegrityViolationException failure = new DataIntegrityViolationException("unrelated constraint");
        when(repository.saveAndFlush(any())).thenThrow(failure);

        assertThatThrownBy(() -> service.decide(client, VERIFIED, KEY)).isSameAs(failure);
    }

    @Test
    void preservesDirectoryFailuresWithoutAccessingTheDatabase() {
        IllegalStateException unavailable = new IllegalStateException("User Service unavailable");
        when(users.findRoleById(client)).thenThrow(unavailable);

        assertThatThrownBy(() -> service.consult(client)).isSameAs(unavailable);
        assertThatThrownBy(() -> service.decide(client, VERIFIED, KEY)).isSameAs(unavailable);
        verifyNoInteractions(repository);
    }

    private void existingClient() {
        when(users.findRoleById(client)).thenReturn(Optional.of("CLIENT"));
    }
}
