package ma.cartati.issuer.card.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.PersistenceException;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.account.enums.AccountClosureReason;
import ma.cartati.issuer.account.service.AccountOpeningAccess;
import ma.cartati.issuer.account.service.ClosureCheckResult;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.card.dto.ClosureReceipt;
import ma.cartati.issuer.card.dto.IssuedCard;
import ma.cartati.issuer.card.entity.PrepaidBalance;
import ma.cartati.issuer.card.enums.CardStatus;
import ma.cartati.issuer.card.enums.CardType;
import ma.cartati.issuer.card.repository.CardClosureRepository;
import ma.cartati.issuer.card.repository.CardRepository;
import ma.cartati.issuer.card.service.CardClosureException.Code;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Request;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Response;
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
public class CardClosureService {
    private final AccountOpeningAccess access;
    private final CardRepository cards;
    private final FundingSourceRepository sources;
    private final Optional<CardPendingOperationCheck> pending;
    private final CardClosureRepository closures;
    private final AuditEventWriter audit;
    private final IdempotencyService idempotency;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final LedgerEntryService ledger;

    public CardClosureService(AccountOpeningAccess access, CardRepository cards, FundingSourceRepository sources,
            Optional<CardPendingOperationCheck> pending, CardClosureRepository closures, AuditEventWriter audit,
            IdempotencyService idempotency, ObjectMapper mapper, @Qualifier("bankAccountClock") Clock clock,
            LedgerEntryService ledger) {
        this.access = access;
        this.cards = cards;
        this.sources = sources;
        this.pending = pending;
        this.closures = closures;
        this.audit = audit;
        this.idempotency = idempotency;
        this.mapper = mapper;
        this.clock = clock;
        this.ledger = ledger;
    }

    @Transactional(propagation = Propagation.NEVER)
    public ClosureReceipt close(UUID cardId, String reason, String key) {
        var actor = access.authenticatedActor().orElseThrow(
                () -> new AuthenticationCredentialsNotFoundException("Authentification requise"));
        if (!"AGENT".equals(actor.role())) {
            throw new AccessDeniedException("Clôture réservée aux agents");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Motif obligatoire");
        }
        var request = new Request(actor.id().toString(), "CARD_CLOSURE", cardId.toString(), key, reason, clock.instant());
        try {
            UUID sourceId = cards.findSourceId(cardId, null).orElseThrow(() -> refusal(Code.CARD_NOT_FOUND));
            try {
                return restore(idempotency.executeReadCommitted(request,
                        () -> closeLocked(cardId, sourceId, actor.id(), reason)));
            } catch (CardClosureException failure) {
                if (failure.code() != Code.CARD_ALREADY_CLOSED) {
                    throw failure;
                }
                return restore(idempotency.replay(request).orElseThrow(() -> failure));
            }
        } catch (DataAccessException | TransactionException | PersistenceException
                | AuditEventWriter.SuccessAuditUnavailable | LedgerEntryService.DuplicateLedgerOperationException failure) {
            throw refusal(Code.CARD_CLOSURE_UNAVAILABLE);
        }
    }

    private Response closeLocked(UUID id, UUID sourceId, UUID agent, String reason) {
        var source = sources.findByIdForUpdate(sourceId).orElseThrow(() -> refusal(Code.CARD_CLOSURE_UNAVAILABLE));
        var card = cards.findById(id).orElseThrow(() -> refusal(Code.CARD_NOT_FOUND));
        boolean prepaid = card.getType() == CardType.PREPAID;
        if (!sourceId.equals(card.getFundingSourceId()) || !source.getHolderId().equals(card.getHolderId())
                || prepaid != (source instanceof PrepaidBalance)) {
            throw refusal(Code.CARD_CLOSURE_UNAVAILABLE);
        }
        var verifiedReason = AccountClosureReason.valueOf(reason);
        if (card.getStatus() == CardStatus.CLOSED) {
            throw refusal(Code.CARD_ALREADY_CLOSED);
        }
        if (card.getStatus() == CardStatus.USED) {
            throw refusal(Code.CARD_NOT_CLOSABLE);
        }
        ClosureCheckResult result;
        try {
            result = pending.map(check -> check.checkPendingOperations(id)).orElse(ClosureCheckResult.UNAVAILABLE);
        } catch (RuntimeException failure) {
            throw refusal(Code.CARD_CLOSURE_UNAVAILABLE);
        }
        if (result == ClosureCheckResult.BLOCKED) {
            throw refusal(Code.CARD_HAS_PENDING_OPERATIONS);
        }
        if (result != ClosureCheckResult.CLEAR) {
            throw refusal(Code.CARD_CLOSURE_UNAVAILABLE);
        }
        var closedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        long returned = 0;
        String operationId = null;
        if (source instanceof PrepaidBalance balance) {
            if (!balance.isActive()) {
                throw refusal(Code.PREPAID_BALANCE_NOT_ACTIVE);
            }
            if (balance.getReservedAmount().signum() != 0) {
                throw refusal(Code.PREPAID_BALANCE_HAS_RESERVATIONS);
            }
            var amount = balance.settleForClosure();
            returned = amount.movePointRight(2).longValueExact();
            if (returned > 0) {
                operationId = id.toString();
                ledger.record(balance, operationId, null, amount, LedgerEntryType.CLOSURE, null, closedAt);
            }
        }
        card.close();
        closures.insert(id, agent, verifiedReason.name(), closedAt);
        audit.recordCardClosure(id);
        try {
            var view = IssuedCard.from(card, prepaid ? null : sourceId);
            return new Response(200, mapper.writeValueAsString(new ClosureReceipt(view, returned, view.currency(), operationId)));
        } catch (JsonProcessingException failure) {
            throw refusal(Code.CARD_CLOSURE_UNAVAILABLE);
        }
    }

    private ClosureReceipt restore(Response response) {
        try {
            return mapper.readValue(response.snapshot(), ClosureReceipt.class);
        } catch (JsonProcessingException failure) {
            throw refusal(Code.CARD_CLOSURE_UNAVAILABLE);
        }
    }

    private static CardClosureException refusal(Code code) {
        return new CardClosureException(code);
    }
}
