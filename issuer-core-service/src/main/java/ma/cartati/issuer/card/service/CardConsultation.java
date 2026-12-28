package ma.cartati.issuer.card.service;

import jakarta.persistence.PersistenceException;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import ma.cartati.issuer.account.service.AccountOpeningAccess;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.card.dto.IssuedCard;
import ma.cartati.issuer.card.dto.PrepaidBalanceResponse;
import ma.cartati.issuer.card.entity.Card;
import ma.cartati.issuer.card.entity.PrepaidBalance;
import ma.cartati.issuer.card.entity.PrepaidCard;
import ma.cartati.issuer.card.repository.CardRepository;
import ma.cartati.issuer.card.service.CardReadException.Code;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import ma.cartati.issuer.integration.UserServiceClient;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CardConsultation {
    private final AccountOpeningAccess access;
    private final CardRepository cards;
    private final FundingSourceRepository sources;
    private final AuditEventWriter audit;
    private final TransactionTemplate reads;

    public CardConsultation(AccountOpeningAccess access, CardRepository cards, FundingSourceRepository sources,
            AuditEventWriter audit, PlatformTransactionManager transactions) {
        this.access = access;
        this.cards = cards;
        this.sources = sources;
        this.audit = audit;
        reads = new TransactionTemplate(transactions);
        reads.setReadOnly(true);
        reads.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    public List<IssuedCard> myCards() {
        var actor = requireActor();
        requireRole("CLIENT".equals(actor.role()), AuditAction.CARD_LIST_VIEW, actor.id());
        return read(() -> list(actor.id()));
    }

    public List<IssuedCard> clientCards(UUID clientId) {
        requireRole("AGENT".equals(requireActor().role()), AuditAction.CARD_LIST_VIEW, clientId);
        try {
            if (access.findTarget(clientId).filter(target -> "CLIENT".equals(target.role())).isEmpty()) {
                audit.recordConsultation(AuditAction.CARD_LIST_VIEW, clientId, false);
                throw new NoSuchElementException("Client introuvable");
            }
        } catch (UserServiceClient.Failure failure) {
            if (failure.status() == HttpStatus.FORBIDDEN) {
                audit.recordConsultation(AuditAction.CARD_LIST_VIEW, clientId, false);
            }
            throw failure;
        }
        var result = read(() -> list(clientId));
        requireAudit(AuditAction.CARD_LIST_VIEW, clientId);
        return result;
    }

    public IssuedCard card(UUID id) {
        return byId(id, AuditAction.CARD_VIEW, card -> Optional.of(project(card)));
    }

    public PrepaidBalanceResponse prepaidBalance(UUID id) {
        return byId(id, AuditAction.CARD_PREPAID_BALANCE_VIEW, card -> {
            if (!(card instanceof PrepaidCard)) {
                return Optional.empty();
            }
            var source = sources.findById(card.getFundingSourceId()).orElse(null);
            if (!(source instanceof PrepaidBalance balance) || !card.getHolderId().equals(balance.getHolderId())) {
                throw new CardReadException(Code.CARD_READ_UNAVAILABLE);
            }
            return Optional.of(new PrepaidBalanceResponse(card.getId(),
                    balance.getBookedBalance().movePointRight(2).longValueExact(),
                    balance.getReservedAmount().movePointRight(2).longValueExact(),
                    balance.getAvailableBalance().movePointRight(2).longValueExact(),
                    balance.getCurrency().getCurrencyCode()));
        });
    }

    private List<IssuedCard> list(UUID holder) {
        return cards.findByHolderIdOrderByIssuedAtDescIdAsc(holder).stream()
                .map(CardConsultation::project).toList();
    }

    private static IssuedCard project(Card card) {
        return IssuedCard.from(card, card instanceof PrepaidCard ? null : card.getFundingSourceId());
    }

    private <T> T byId(UUID id, AuditAction action, Function<Card, Optional<T>> project) {
        var actor = requireActor();
        boolean agent = "AGENT".equals(actor.role());
        requireRole(agent || "CLIENT".equals(actor.role()), action, id);
        var value = read(() -> (agent ? cards.findById(id) : cards.findByIdAndHolderId(id, actor.id())).flatMap(project));
        if (value.isEmpty()) {
            audit.recordConsultation(action, id, false);
            throw new CardReadException(Code.CARD_NOT_FOUND);
        }
        if (agent) {
            requireAudit(action, id);
        }
        return value.orElseThrow();
    }

    private AccountOpeningAccess.Actor requireActor() {
        return access.authenticatedActor().orElseThrow(
                () -> new AuthenticationCredentialsNotFoundException("Authentification requise"));
    }

    private void requireRole(boolean allowed, AuditAction action, UUID id) {
        if (!allowed) {
            audit.recordConsultation(action, id, false);
            throw new AccessDeniedException("Consultation de carte interdite");
        }
    }

    private void requireAudit(AuditAction action, UUID id) {
        if (!audit.recordConsultation(action, id, true)) {
            throw new CardReadException(Code.CARD_READ_UNAVAILABLE);
        }
    }

    private <T> T read(Supplier<T> operation) {
        try {
            return reads.execute(status -> operation.get());
        } catch (DataAccessException | TransactionException | PersistenceException failure) {
            throw new CardReadException(Code.CARD_READ_UNAVAILABLE);
        }
    }
}
