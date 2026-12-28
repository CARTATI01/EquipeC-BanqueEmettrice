package ma.cartati.issuer.audit.service;

import jakarta.persistence.PersistenceException;
import java.time.Clock;
import java.util.UUID;
import ma.cartati.issuer.audit.entity.AuditEvent;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.audit.enums.AuditBusinessReason;
import ma.cartati.issuer.audit.enums.AuditOutcome;
import ma.cartati.issuer.audit.enums.AuditReasonCode;
import ma.cartati.issuer.audit.enums.AuditResourceType;
import ma.cartati.issuer.audit.repository.AuditEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AuditEventWriter {

    private static final Logger LOG = LoggerFactory.getLogger(AuditEventWriter.class);
    private final AuditEventRepository events;
    private final AuditActorContext actors;
    private final Clock clock;
    private final TransactionTemplate independentWrite;

    AuditEventWriter(AuditEventRepository events, AuditActorContext actors, @Qualifier("auditClock") Clock clock,
                     PlatformTransactionManager transactions) {
        this.events = events;
        this.actors = actors;
        this.clock = clock;
        this.independentWrite = new TransactionTemplate(transactions);
        independentWrite.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordSuccess(AuditAction action, UUID accountId, String transactionId) {
        insertSuccess(event(action, AuditResourceType.BANK_ACCOUNT, accountId, transactionId, AuditOutcome.SUCCESS, null));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordCardIssuance(UUID cardId) {
        insertSuccess(event(AuditAction.CARD_ISSUANCE, AuditResourceType.CARD, cardId, null, AuditOutcome.SUCCESS, null));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordCardRecharge(UUID cardId) {
        insertSuccess(event(AuditAction.CARD_RECHARGE, AuditResourceType.CARD, cardId, null, AuditOutcome.SUCCESS, null));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordCardOpposition(UUID cardId) {
        insertSuccess(event(AuditAction.CARD_OPPOSITION, AuditResourceType.CARD, cardId, null, AuditOutcome.SUCCESS, null));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordCardClosure(UUID cardId) {
        insertSuccess(event(AuditAction.CARD_CLOSURE, AuditResourceType.CARD, cardId, null, AuditOutcome.SUCCESS, null));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordCardReveal(UUID cardId) {
        insertSuccess(event(AuditAction.CARD_REVEAL, AuditResourceType.CARD, cardId, null, AuditOutcome.SUCCESS, null));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordStatusChange(AuditAction action, UUID accountId, AuditBusinessReason reason) {
        var actor = actors.requireActor();
        insertSuccess(new AuditEvent(actor.id(), actor.role(), action, AuditResourceType.BANK_ACCOUNT, accountId,
                null, null, clock.instant(), AuditOutcome.SUCCESS, java.util.Objects.requireNonNull(reason)));
    }

    private void insertSuccess(AuditEvent event) {
        try {
            events.insert(event);
        } catch (DataAccessException | PersistenceException failure) {
            throw new SuccessAuditUnavailable();
        }
    }

    public static final class SuccessAuditUnavailable extends IllegalStateException {
        private SuccessAuditUnavailable() {
            super("Success audit could not be recorded");
        }
    }

    /**
     * Call outside the completed business transaction while the authenticated actor is still available.
     * Returns false when the attempt could not be audited. The caller retains the original failure.
     */
    public boolean recordFailedAttempt(AuditAction action, UUID targetId, String transactionId, AuditReasonCode reason) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            LOG.warn("Failed-attempt audit requires a completed business transaction");
            return false;
        }
        try {
            var outcome = switch (reason) {
                case BUSINESS_RULE_REJECTED -> AuditOutcome.REJECTED;
                case TECHNICAL_FAILURE -> AuditOutcome.FAILURE;
            };
            var resource = action == AuditAction.ACCOUNT_OPENING ? AuditResourceType.CLIENT : AuditResourceType.BANK_ACCOUNT;
            var event = event(action, resource, targetId, transactionId, outcome, reason);
            independentWrite.executeWithoutResult(status -> events.insert(event));
            return true;
        } catch (RuntimeException failure) {
            LOG.warn("Failed-attempt audit could not be recorded");
            return false;
        }
    }

    /**
     * Returns true only after the dedicated audit transaction commits.
     */
    public boolean recordConsultation(AuditAction action, UUID targetId, boolean allowed) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            LOG.warn("Consultation audit requires a completed read transaction");
            return false;
        }
        try {
            var resource = switch (action) {
                case ACCOUNT_LIST_VIEW, CARD_LIST_VIEW -> AuditResourceType.CLIENT;
                case ACCOUNT_VIEW, ACCOUNT_BALANCE_VIEW, ACCOUNT_OPERATIONS_VIEW -> AuditResourceType.BANK_ACCOUNT;
                case CARD_VIEW, CARD_PREPAID_BALANCE_VIEW -> AuditResourceType.CARD;
                default -> throw new IllegalArgumentException("Invalid consultation audit action");
            };
            var outcome = allowed ? AuditOutcome.SUCCESS : AuditOutcome.REJECTED;
            var reason = allowed ? null : AuditReasonCode.BUSINESS_RULE_REJECTED;
            var event = event(action, resource, targetId, null, outcome, reason);
            independentWrite.executeWithoutResult(status -> events.insert(event));
            return true;
        } catch (RuntimeException failure) {
            LOG.warn("Consultation audit could not be recorded");
            return false;
        }
    }

    private AuditEvent event(AuditAction action, AuditResourceType resource, UUID target, String transactionId,
                             AuditOutcome outcome, AuditReasonCode reason) {
        var actor = actors.requireActor();
        return new AuditEvent(actor.id(), actor.role(), action, resource, target, transactionId, reason, clock.instant(),
                outcome);
    }
}
