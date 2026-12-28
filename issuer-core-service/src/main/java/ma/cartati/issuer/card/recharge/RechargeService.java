package ma.cartati.issuer.card.recharge;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.card.entity.PrepaidBalance;
import ma.cartati.issuer.card.entity.PrepaidCard;
import ma.cartati.issuer.card.enums.CardStatus;
import ma.cartati.issuer.card.enums.CardType;
import ma.cartati.issuer.card.repository.CardRepository;
import ma.cartati.issuer.card.recharge.RechargeRejection.Code;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.idempotency.service.IdempotencyService.IdempotencyConflictException;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Request;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Response;
import ma.cartati.issuer.identity.service.AuthenticatedIdentityContext;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;
import ma.cartati.issuer.ledger.service.LedgerEntryService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RechargeService {
    private final AuthenticatedIdentityContext authentication;
    private final CardRepository cards;
    private final FundingSourceRepository sources;
    private final RechargeRepository recharges;
    private final LedgerEntryService ledger;
    private final AuditEventWriter audit;
    private final IdempotencyService idempotency;
    private final Clock clock;

    RechargeService(AuthenticatedIdentityContext authentication, CardRepository cards, FundingSourceRepository sources,
            RechargeRepository recharges, LedgerEntryService ledger, AuditEventWriter audit,
            IdempotencyService idempotency, @Qualifier("bankAccountClock") Clock clock) {
        this.authentication = authentication;
        this.cards = cards;
        this.sources = sources;
        this.recharges = recharges;
        this.ledger = ledger;
        this.audit = audit;
        this.idempotency = idempotency;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.NEVER)
    public Result recharge(UUID cardId, String operationId, long cents, String currency, String key) {
        var actor = authentication.currentActor().orElseThrow(
                () -> new AuthenticationCredentialsNotFoundException("Recharge requires authentication"));
        if (!"AGENT".equals(actor.role())) {
            throw new AccessDeniedException("Recharge requires an agent");
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        try {
            // Read only the immutable association. No card or funding entity enters the context before the lock.
            UUID sourceId = cards.findPrepaidSourceId(cardId)
                    .orElseThrow(() -> new RechargeRejection(Code.CARD_NOT_FOUND));
            var proposed = new Recharge(sourceId, operationId, cents, currency, actor.id(), now);
            var request = new Request(actor.id().toString(), "PREPAID_RECHARGE", sourceId.toString(), key,
                    cents + ":" + currency + ":" + operationId, now);
            var response = idempotency.executeReadCommitted(request, () -> apply(cardId, sourceId, operationId, proposed));
            return new Result(operationId, cents, currency, Instant.parse(response.snapshot()), sourceId);
        } catch (DataAccessException | TransactionException | jakarta.persistence.PersistenceException
                | AuditEventWriter.SuccessAuditUnavailable failure) {
            throw new RechargeRejection(Code.RECHARGE_UNAVAILABLE);
        }
    }

    private Response apply(UUID cardId, UUID sourceId, String operationId, Recharge proposed) {
        if (!(sources.findByIdForUpdate(sourceId).orElse(null) instanceof PrepaidBalance balance)) {
            throw new RechargeRejection(Code.RECHARGE_UNAVAILABLE);
        }
        var previous = recharges.findBySourceAndOperation(sourceId, operationId);
        if (previous.isPresent()) {
            var historical = previous.orElseThrow();
            if (!historical.matches(proposed)) {
                throw new IdempotencyConflictException();
            }
            return success(historical);
        }

        if (!(cards.findById(cardId).orElse(null) instanceof PrepaidCard card)
                || !sourceId.equals(card.getFundingSourceId()) || !balance.getHolderId().equals(card.getHolderId())) {
            throw new RechargeRejection(Code.RECHARGE_UNAVAILABLE);
        }
        validate(card, balance, proposed);
        balance.credit(proposed.amount());
        recharges.insert(proposed);
        ledger.record(balance, operationId, null, proposed.amount(), LedgerEntryType.RECHARGE, null, proposed.createdAt());
        audit.recordCardRecharge(cardId);
        return success(proposed);
    }

    private void validate(PrepaidCard card, PrepaidBalance balance, Recharge proposed) {
        if (card.getStatus() == CardStatus.EXPIRED) {
            throw new RechargeRejection(Code.CARD_EXPIRED);
        }
        if (card.getStatus() != CardStatus.ACTIVE) {
            throw new RechargeRejection(Code.CARD_NOT_ACTIVE);
        }
        if (LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).isAfter(card.getExpirationDate())) {
            throw new RechargeRejection(Code.CARD_EXPIRED);
        }
        if (!balance.isActive()) {
            throw new RechargeRejection(Code.PREPAID_BALANCE_NOT_ACTIVE);
        }
        var policy = card.getPolicy();
        if (policy.getType() != CardType.PREPAID || policy.getIdentificationLevel() != card.getIdentificationLevel()
                || !policy.getCurrency().equals(balance.getCurrency()) || policy.getProvisionMax() == null) {
            throw new RechargeRejection(Code.RECHARGE_UNAVAILABLE);
        }
        if (balance.getBookedBalance().add(proposed.amount()).compareTo(policy.getProvisionMax()) > 0) {
            throw new RechargeRejection(Code.PREPAID_PROVISION_LIMIT_EXCEEDED);
        }
    }

    private static Response success(Recharge recharge) {
        return new Response(201, recharge.createdAt().toString());
    }

    public record Result(String operationId, long amount, String currency, Instant createdAt, UUID fundingSourceId) {}
}
