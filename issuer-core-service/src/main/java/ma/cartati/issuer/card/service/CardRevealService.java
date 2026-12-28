package ma.cartati.issuer.card.service;

import jakarta.persistence.PersistenceException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.UUID;
import ma.cartati.issuer.account.service.AccountOpeningAccess;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.card.entity.CardRevealRequest;
import ma.cartati.issuer.card.enums.CardStatus;
import ma.cartati.issuer.card.repository.CardRepository;
import ma.cartati.issuer.card.repository.CardRevealRequestRepository;
import ma.cartati.issuer.card.security.CardVerificationService;
import ma.cartati.issuer.card.security.PanCryptography;
import ma.cartati.issuer.funding.enums.FundingSourceStatus;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import ma.cartati.issuer.integration.UserServiceClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@ConditionalOnProperty(name = "issuer.card.reveal.enabled", havingValue = "true")
public class CardRevealService {
    private static final int MAX_ATTEMPTS = 3;
    private final AccountOpeningAccess access;
    private final CardRepository cards;
    private final FundingSourceRepository sources;
    private final CardRevealRequestRepository requests;
    private final JdbcTemplate jdbc;
    private final UserServiceClient users;
    private final ObjectProvider<PanCryptography> pan;
    private final ObjectProvider<CardVerificationService> cvv;
    private final AuditEventWriter audit;
    private final Clock clock;
    private final TransactionTemplate transaction;

    public CardRevealService(AccountOpeningAccess access, CardRepository cards, FundingSourceRepository sources,
            CardRevealRequestRepository requests, JdbcTemplate jdbc, UserServiceClient users,
            ObjectProvider<PanCryptography> pan, ObjectProvider<CardVerificationService> cvv,
            AuditEventWriter audit, @Qualifier("bankAccountClock") Clock clock, PlatformTransactionManager manager) {
        this.access = access;
        this.cards = cards;
        this.sources = sources;
        this.requests = requests;
        this.jdbc = jdbc;
        this.users = users;
        this.pan = pan;
        this.cvv = cvv;
        this.audit = audit;
        this.clock = clock;
        this.transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Transactional(propagation = Propagation.NEVER)
    public Ticket create(UUID cardId) {
        UUID actor = client();
        try {
            return transaction.execute(status -> {
                requireEligible(cardId, actor);
                var request = requests.save(new CardRevealRequest(cardId, actor, clock.instant()));
                return new Ticket(request.getId(), request.getExpiresAt());
            });
        } catch (DataAccessException | PersistenceException | TransactionException failure) {
            throw unavailable();
        }
    }

    @Transactional(propagation = Propagation.NEVER)
    public Details consume(UUID cardId, UUID requestId, String bearer, char[] password) {
        try {
            UUID actor = client();
            transaction.executeWithoutResult(status -> {
                requireEligible(cardId, actor);
                if (!requests.existsByIdAndCardIdAndClientIdAndConsumedAtIsNullAndExpiresAtAfter(
                        requestId, cardId, actor, clock.instant())) {
                    throw unusable();
                }
                countAttempt(actor, cardId);
            });

            users.confirmClientLogin(actor, bearer, password);
            return transaction.execute(status -> reveal(cardId, requestId, actor));
        } catch (DataAccessException | PersistenceException | TransactionException | IllegalStateException failure) {
            throw unavailable();
        } finally {
            if (password != null) {
                Arrays.fill(password, '\0');
            }
        }
    }

    private Details reveal(UUID cardId, UUID requestId, UUID actor) {
        LocalDate expiration = requireEligible(cardId, actor);
        if (requests.consume(requestId, cardId, actor, clock.instant()) != 1) {
            throw unusable();
        }
        var protection = pan.getIfAvailable();
        var verification = cvv.getIfAvailable();
        if (protection == null || verification == null) {
            throw unavailable();
        }
        byte[] clearPan = protection.decryptForReveal(requestId, actor, cardId);
        byte[] code = null;
        try {
            code = verification.generateForReveal(cardId, clearPan, YearMonth.from(expiration));
            audit.recordCardReveal(cardId);
            return new Details(new String(clearPan, StandardCharsets.US_ASCII), expiration,
                    new String(code, StandardCharsets.US_ASCII));
        } finally {
            Arrays.fill(clearPan, (byte) 0);
            if (code != null) {
                Arrays.fill(code, (byte) 0);
            }
        }
    }

    private LocalDate requireEligible(UUID cardId, UUID actor) {
        UUID sourceId = cards.findSourceId(cardId, actor).orElseThrow(CardRevealService::notFound);
        var source = sources.findByIdForUpdate(sourceId).orElseThrow(CardRevealService::unavailable);
        var card = cards.findByIdAndHolderId(cardId, actor).orElseThrow(CardRevealService::notFound);
        if (!actor.equals(source.getHolderId()) || !sourceId.equals(card.getFundingSourceId())) {
            throw unavailable();
        }
        if (source.getStatus() != FundingSourceStatus.ACTIVE || card.getStatus() != CardStatus.ACTIVE
                || card.isExpiredAt(clock.instant())) {
            throw new CardRevealException(HttpStatus.CONFLICT, "CARD_REVEAL_INELIGIBLE");
        }
        return card.getExpirationDate();
    }

    private void countAttempt(UUID actor, UUID cardId) {
        // Serialize admission for this actor across instances; READ COMMITTED sees the previous insert after waiting.
        jdbc.queryForList("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(CAST(? AS text), 4301))", actor);
        Boolean limited = jdbc.queryForObject("""
                SELECT count(*) >= ? OR count(*) FILTER (WHERE card_id = ?) >= ?
                FROM card_reveal_attempts
                WHERE client_id = ? AND attempted_at > statement_timestamp() - INTERVAL '5 minutes'
                """, Boolean.class, MAX_ATTEMPTS, cardId, MAX_ATTEMPTS, actor);
        if (!Boolean.FALSE.equals(limited)) {
            throw new CardRevealException(HttpStatus.TOO_MANY_REQUESTS, "CARD_REVEAL_RATE_LIMITED");
        }
        jdbc.update("""
                INSERT INTO card_reveal_attempts (id, client_id, card_id, attempted_at)
                VALUES (?, ?, ?, statement_timestamp())
                """, UUID.randomUUID(), actor, cardId);
    }

    private UUID client() {
        var actor = access.authenticatedActor().orElseThrow(
                () -> new AuthenticationCredentialsNotFoundException("Authentication required"));
        if (!"CLIENT".equals(actor.role())) {
            throw new AccessDeniedException("Access denied");
        }
        return actor.id();
    }

    private static CardRevealException notFound() {
        return new CardRevealException(HttpStatus.NOT_FOUND, "CARD_NOT_FOUND");
    }

    private static CardRevealException unusable() {
        return new CardRevealException(HttpStatus.CONFLICT, "CARD_REVEAL_REQUEST_UNUSABLE");
    }

    private static CardRevealException unavailable() {
        return new CardRevealException(HttpStatus.SERVICE_UNAVAILABLE, "CARD_REVEAL_UNAVAILABLE");
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "CardRevealTicket")
    public record Ticket(UUID requestId, Instant expiresAt) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "CardSensitiveDetails")
    public record Details(@io.swagger.v3.oas.annotations.media.Schema(pattern = "^[0-9]{16}$") String pan,
            LocalDate expirationDate, @io.swagger.v3.oas.annotations.media.Schema(pattern = "^[0-9]{3}$") String cvv) {
        @Override
        public String toString() { return "Details[redacted]"; }
    }
}
