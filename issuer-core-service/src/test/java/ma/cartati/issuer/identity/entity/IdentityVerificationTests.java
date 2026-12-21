package ma.cartati.issuer.identity.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.identity.enums.IdentityStatus;
import org.junit.jupiter.api.Test;

class IdentityVerificationTests {

    private static final UUID AGENT = UUID.randomUUID();
    private static final Instant DECISION_TIME = Instant.parse("2026-12-20T12:00:00Z");
    private final UUID clientId = UUID.randomUUID();
    private final IdentityVerification verification = new IdentityVerification(clientId);

    @Test
    void startsUnverifiedWithoutDecisionMetadata() {
        assertThat(verification.getClientId()).isEqualTo(clientId);
        assertThat(verification.getStatus()).isEqualTo(IdentityStatus.UNVERIFIED);
        assertThat(verification.isVerified()).isFalse();
        assertThat(verification.getVerifiedBy()).isNull();
        assertThat(verification.getDecidedAt()).isNull();
        assertThatNullPointerException().isThrownBy(() -> new IdentityVerification(null));
    }

    @Test
    void approvesUnverifiedIdentity() {
        verification.approve(AGENT, DECISION_TIME);

        assertThat(verification.getStatus()).isEqualTo(IdentityStatus.VERIFIED);
        assertThat(verification.isVerified()).isTrue();
        assertThat(verification.getVerifiedBy()).isEqualTo(AGENT);
        assertThat(verification.getDecidedAt()).isEqualTo(DECISION_TIME);
    }

    @Test
    void rejectsUnverifiedIdentity() {
        verification.reject(AGENT, DECISION_TIME);

        assertThat(verification.getStatus()).isEqualTo(IdentityStatus.REJECTED);
        assertThat(verification.isVerified()).isFalse();
        assertThat(verification.getVerifiedBy()).isEqualTo(AGENT);
        assertThat(verification.getDecidedAt()).isEqualTo(DECISION_TIME);
    }

    @Test
    void approvesRejectedIdentityWithTheNewDecisionMetadata() {
        verification.reject(AGENT, DECISION_TIME);
        UUID reviewingAgent = UUID.randomUUID();
        Instant reviewTime = DECISION_TIME.plusSeconds(60);

        verification.approve(reviewingAgent, reviewTime);

        assertThat(verification.isVerified()).isTrue();
        assertThat(verification.getVerifiedBy()).isEqualTo(reviewingAgent);
        assertThat(verification.getDecidedAt()).isEqualTo(reviewTime);
    }

    @Test
    void refusesFurtherDecisionsOnVerifiedIdentity() {
        verification.approve(AGENT, DECISION_TIME);
        UUID otherAgent = UUID.randomUUID();
        Instant later = DECISION_TIME.plusSeconds(60);

        assertThatIllegalStateException().isThrownBy(() -> verification.reject(otherAgent, later));
        assertThatIllegalStateException().isThrownBy(() -> verification.approve(otherAgent, later));
        assertThat(verification.isVerified()).isTrue();
        assertThat(verification.getVerifiedBy()).isEqualTo(AGENT);
        assertThat(verification.getDecidedAt()).isEqualTo(DECISION_TIME);
    }

    @Test
    void refusesRepeatedRejection() {
        verification.reject(AGENT, DECISION_TIME);

        assertThatIllegalStateException().isThrownBy(
                () -> verification.reject(UUID.randomUUID(), DECISION_TIME.plusSeconds(60)));
        assertThat(verification.getStatus()).isEqualTo(IdentityStatus.REJECTED);
        assertThat(verification.getVerifiedBy()).isEqualTo(AGENT);
        assertThat(verification.getDecidedAt()).isEqualTo(DECISION_TIME);
    }

    @Test
    void requiresAgentAndDateWithoutPartiallyRecordingDecision() {
        assertThatNullPointerException().isThrownBy(() -> verification.approve(null, DECISION_TIME));
        assertThatNullPointerException().isThrownBy(() -> verification.approve(AGENT, null));
        assertThatNullPointerException().isThrownBy(() -> verification.reject(null, DECISION_TIME));
        assertThatNullPointerException().isThrownBy(() -> verification.reject(AGENT, null));

        assertThat(verification.getStatus()).isEqualTo(IdentityStatus.UNVERIFIED);
        assertThat(verification.getVerifiedBy()).isNull();
        assertThat(verification.getDecidedAt()).isNull();
    }
}
