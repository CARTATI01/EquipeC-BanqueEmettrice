package ma.cartati.issuer.identity.service;

import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.identity.entity.IdentityVerification;
import ma.cartati.issuer.identity.enums.IdentityStatus;
import ma.cartati.issuer.identity.repository.IdentityVerificationRepository;
import ma.cartati.issuer.identity.service.IdentityVerificationService.InvalidTransitionException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
class IdentityVerificationDecisionWriter {

    private final IdentityVerificationRepository repository;

    IdentityVerificationDecisionWriter(IdentityVerificationRepository repository) {
        this.repository = repository;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    void record(UUID clientId, IdentityStatus decision, UUID agentId, Instant decidedAt) {
        IdentityVerification verification = repository.findByClientId(clientId)
                .orElseGet(() -> new IdentityVerification(clientId));
        try {
            if (decision == IdentityStatus.VERIFIED) {
                verification.approve(agentId, decidedAt);
            } else {
                verification.reject(agentId, decidedAt);
            }
        } catch (IllegalStateException failure) {
            throw new InvalidTransitionException(failure);
        }
        repository.saveAndFlush(verification);
    }

}
