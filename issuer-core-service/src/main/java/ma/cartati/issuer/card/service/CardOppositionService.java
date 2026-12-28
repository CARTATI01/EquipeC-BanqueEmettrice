package ma.cartati.issuer.card.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.PersistenceException;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.issuer.account.service.AccountOpeningAccess;
import ma.cartati.issuer.audit.enums.AuditActorRole;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.card.dto.IssuedCard;
import ma.cartati.issuer.card.entity.CardOpposition;
import ma.cartati.issuer.card.entity.PrepaidCard;
import ma.cartati.issuer.card.enums.CardOppositionReason;
import ma.cartati.issuer.card.enums.CardStatus;
import ma.cartati.issuer.card.repository.CardOppositionRepository;
import ma.cartati.issuer.card.repository.CardRepository;
import ma.cartati.issuer.card.service.CardOppositionException.Code;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Request;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Response;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CardOppositionService {
    private final AccountOpeningAccess access;
    private final CardRepository cards;
    private final FundingSourceRepository sources;
    private final CardOppositionRepository oppositions;
    private final AuditEventWriter audit;
    private final IdempotencyService idempotency;
    private final ObjectMapper mapper;
    private final Clock clock;

    public CardOppositionService(AccountOpeningAccess access, CardRepository cards, FundingSourceRepository sources,
            CardOppositionRepository oppositions, AuditEventWriter audit, IdempotencyService idempotency,
            ObjectMapper mapper, @Qualifier("bankAccountClock") Clock clock) {
        this.access = access;
        this.cards = cards;
        this.sources = sources;
        this.oppositions = oppositions;
        this.audit = audit;
        this.idempotency = idempotency;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.NEVER)
    public IssuedCard oppose(UUID cardId, CardOppositionReason reason, String key) {
        var actor = access.authenticatedActor().orElseThrow(
                () -> new AuthenticationCredentialsNotFoundException("Authentification requise"));
        boolean client = "CLIENT".equals(actor.role());
        if (!client && !"AGENT".equals(actor.role())) {
            throw new AccessDeniedException("Opposition non autorisée");
        }
        Objects.requireNonNull(reason, "reason");
        var request = new Request(actor.id().toString(), "CARD_OPPOSITION", cardId.toString(),
                key, reason.name(), clock.instant());
        try {
            // Authorize each call before reading a stored result. The holder and source references are immutable.
            UUID holder = client ? actor.id() : null;
            UUID sourceId = cards.findSourceId(cardId, holder)
                    .orElseThrow(() -> new CardOppositionException(Code.CARD_NOT_FOUND));
            try {
                return restore(idempotency.executeReadCommitted(request, () -> apply(cardId, sourceId, holder, actor, reason)));
            } catch (CardOppositionException refusal) {
                if (refusal.code() != Code.CARD_ALREADY_BLOCKED) {
                    throw refusal;
                }
                return restore(idempotency.replay(request).orElseThrow(() -> refusal));
            }
        } catch (DataAccessException | TransactionException | PersistenceException
                | AuditEventWriter.SuccessAuditUnavailable failure) {
            throw new CardOppositionException(Code.CARD_OPPOSITION_UNAVAILABLE);
        }
    }

    private Response apply(UUID id, UUID sourceId, UUID holder, AccountOpeningAccess.Actor actor, CardOppositionReason reason) {
        var source = sources.findByIdForUpdate(sourceId)
                .orElseThrow(() -> new CardOppositionException(Code.CARD_OPPOSITION_UNAVAILABLE));
        var card = (holder == null ? cards.findById(id) : cards.findByIdAndHolderId(id, holder))
                .orElseThrow(() -> new CardOppositionException(Code.CARD_NOT_FOUND));
        if (!sourceId.equals(card.getFundingSourceId()) || !source.getHolderId().equals(card.getHolderId())) {
            throw new CardOppositionException(Code.CARD_OPPOSITION_UNAVAILABLE);
        }
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (card.getStatus() == CardStatus.BLOCKED) {
            throw new CardOppositionException(Code.CARD_ALREADY_BLOCKED);
        }
        if (card.getStatus() == CardStatus.EXPIRED || (card.getStatus() == CardStatus.ACTIVE && card.isExpiredAt(now))) {
            throw new CardOppositionException(Code.CARD_EXPIRED);
        }
        if (card.getStatus() != CardStatus.ACTIVE) {
            throw new CardOppositionException(Code.CARD_NOT_ACTIVE);
        }
        card.oppose(now);
        oppositions.insert(new CardOpposition(id, actor.id(), AuditActorRole.valueOf(actor.role()), reason, now));
        audit.recordCardOpposition(id);
        try {
            return new Response(200, mapper.writeValueAsString(
                    IssuedCard.from(card, card instanceof PrepaidCard ? null : sourceId)));
        } catch (JsonProcessingException failure) {
            throw new CardOppositionException(Code.CARD_OPPOSITION_UNAVAILABLE);
        }
    }

    private IssuedCard restore(Response response) {
        try {
            return mapper.readValue(response.snapshot(), IssuedCard.class);
        } catch (JsonProcessingException failure) {
            throw new CardOppositionException(Code.CARD_OPPOSITION_UNAVAILABLE);
        }
    }
}
