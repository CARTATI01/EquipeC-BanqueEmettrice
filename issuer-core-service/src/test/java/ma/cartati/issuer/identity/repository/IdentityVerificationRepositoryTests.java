package ma.cartati.issuer.identity.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.IsolatedH2IntegrationTest;
import ma.cartati.issuer.common.UniqueConstraint;
import ma.cartati.issuer.identity.entity.IdentityVerification;
import ma.cartati.issuer.identity.enums.IdentityStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
class IdentityVerificationRepositoryTests extends IsolatedH2IntegrationTest {

    @Autowired
    private IdentityVerificationRepository repository;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void persistsAndFindsVerificationByClientIdWithDecisionAndVersion() {
        UUID clientId = UUID.randomUUID();
        IdentityVerification initial = repository.saveAndFlush(new IdentityVerification(clientId));
        UUID id = initial.getId();
        Long version = initial.getVersion();
        assertThat(id).isNotNull();
        assertThat(version).isNotNull();
        entityManager.clear();

        IdentityVerification verification = repository.findByClientId(clientId).orElseThrow();
        assertThat(verification.getId()).isEqualTo(id);
        assertThat(verification.getStatus()).isEqualTo(IdentityStatus.UNVERIFIED);
        assertThat(verification.getVerifiedBy()).isNull();
        assertThat(verification.getDecidedAt()).isNull();

        UUID agentId = UUID.randomUUID();
        Instant decisionTime = Instant.parse("2026-12-20T12:00:00.123456Z");
        verification.approve(agentId, decisionTime);
        repository.flush();
        entityManager.clear();

        IdentityVerification updated = repository.findByClientId(clientId).orElseThrow();
        assertThat(updated.getId()).isEqualTo(id);
        assertThat(updated.isVerified()).isTrue();
        assertThat(updated.getVerifiedBy()).isEqualTo(agentId);
        assertThat(updated.getDecidedAt()).isEqualTo(decisionTime);
        assertThat(updated.getVersion()).isEqualTo(version + 1);
        assertThat(jdbc.queryForObject(
                "SELECT status FROM identity_verifications WHERE id = ?", String.class, id))
                .isEqualTo("VERIFIED");
    }

    @Test
    void rejectsAnotherVerificationForTheSameClient() {
        UUID clientId = UUID.randomUUID();
        repository.saveAndFlush(new IdentityVerification(clientId));

        assertThatThrownBy(() -> repository.saveAndFlush(new IdentityVerification(clientId)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(failure -> assertThat(UniqueConstraint.IDENTITY_CLIENT.matches(failure)).isTrue());
    }

    @Test
    void databaseRejectsDecisionWithoutAgentAndDate() {
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO identity_verifications (id, client_id, status, version) VALUES (?, ?, ?, ?)",
                UUID.randomUUID(), UUID.randomUUID(), "VERIFIED", 0L))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
