package ma.cartati.issuer.audit.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import ma.cartati.issuer.audit.entity.AuditEvent;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.audit.enums.AuditActorRole;
import ma.cartati.issuer.audit.enums.AuditOutcome;
import ma.cartati.issuer.audit.enums.AuditReasonCode;
import ma.cartati.issuer.audit.enums.AuditResourceType;
import ma.cartati.issuer.audit.repository.AuditEventRepository;
import ma.cartati.issuer.integration.UserServiceClient.UserProfile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

@ExtendWith(OutputCaptureExtension.class)
class AuditEventWriterTests {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final String FAKE_CREDENTIAL = "fictional-credential-marker";
    private final AuditEventRepository events = mock(AuditEventRepository.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final AuditEventWriter writer = new AuditEventWriter(events, new AuditActorContext(),
            Clock.fixed(NOW, ZoneOffset.UTC), transactions);

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void usesTheAuthenticatedActorAndClockAndPreservesTheCorrelationId() {
        UUID agent = authenticate();
        UUID account = UUID.randomUUID();
        writer.recordSuccess(AuditAction.ACCOUNT_OPENING, account, "Acquirer-Ref_01");

        var captured = ArgumentCaptor.forClass(AuditEvent.class);
        verify(events).insert(captured.capture());
        assertThat(captured.getValue()).extracting("actorId", "actorRole", "resourceId", "occurredAt", "transactionId")
                .containsExactly(agent, AuditActorRole.AGENT, account, NOW, "Acquirer-Ref_01");
        assertThat(captured.getValue().toString()).doesNotContain(FAKE_CREDENTIAL, "Acquirer-Ref_01");
    }

    @Test
    void rejectsAnUnauthenticatedActor() {
        assertThatThrownBy(() -> writer.recordSuccess(AuditAction.ACCOUNT_OPENING, UUID.randomUUID(), null))
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
    }

    @Test
    void rejectsInconsistentAuditFields() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> new AuditEvent(id, AuditActorRole.AGENT, AuditAction.ACCOUNT_OPENING,
                AuditResourceType.BANK_ACCOUNT, id, null, AuditReasonCode.BUSINESS_RULE_REJECTED, NOW,
                AuditOutcome.SUCCESS)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AuditEvent(id, AuditActorRole.AGENT, AuditAction.ACCOUNT_OPENING,
                AuditResourceType.BANK_ACCOUNT, id, null, AuditReasonCode.TECHNICAL_FAILURE, NOW,
                AuditOutcome.FAILURE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AuditEvent(id, AuditActorRole.AGENT, AuditAction.ACCOUNT_CLOSURE,
                AuditResourceType.BANK_ACCOUNT, id, "unsafe\nidentifier", null, NOW,
                AuditOutcome.SUCCESS)).isInstanceOf(IllegalArgumentException.class);
        assertThat(AuditEvent.class.getMethods()).noneMatch(method -> method.getName().startsWith("set"));
    }

    @Test
    void hidesDatabaseDetailsWhenAuditInsertionFails(CapturedOutput output) {
        authenticate();
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        doThrow(new DataIntegrityViolationException(FAKE_CREDENTIAL)).when(events).insert(any());
        assertThatThrownBy(() -> writer.recordStatusChange(AuditAction.ACCOUNT_CLOSURE, UUID.randomUUID(),
                ma.cartati.issuer.audit.enums.AuditBusinessReason.CUSTOMER_REQUEST))
                .isInstanceOf(IllegalStateException.class).hasMessage("Success audit could not be recorded").hasNoCause();
        assertThat(writer.recordFailedAttempt(AuditAction.ACCOUNT_CLOSURE, UUID.randomUUID(), null,
                AuditReasonCode.TECHNICAL_FAILURE)).isFalse();
        assertThat(output.getAll()).contains("Failed-attempt audit could not be recorded").doesNotContain(FAKE_CREDENTIAL);
    }

    private UUID authenticate() {
        UUID id = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                new UserProfile(id, "AGENT"), FAKE_CREDENTIAL, List.of()));
        return id;
    }
}
