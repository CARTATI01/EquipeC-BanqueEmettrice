package ma.cartati.issuer.card.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.PersistenceException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.UUID;
import ma.cartati.issuer.account.entity.BankAccount;
import ma.cartati.issuer.account.service.AccountOpeningAccess;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.card.dto.IssuedCard;
import ma.cartati.issuer.card.entity.ClassicCard;
import ma.cartati.issuer.card.entity.Card;
import ma.cartati.issuer.card.entity.PrepaidBalance;
import ma.cartati.issuer.card.entity.PrepaidCard;
import ma.cartati.issuer.card.entity.VirtualCard;
import ma.cartati.issuer.card.enums.CardType;
import ma.cartati.issuer.card.enums.IdentificationLevel;
import ma.cartati.issuer.card.repository.CardLimitPolicyRepository;
import ma.cartati.issuer.card.repository.PrepaidBalanceRepository;
import ma.cartati.issuer.card.security.CardVerificationService;
import ma.cartati.issuer.common.UniqueConstraint;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import ma.cartati.issuer.funding.entity.FundingSource;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Request;
import ma.cartati.issuer.idempotency.service.IdempotencyService.Response;
import ma.cartati.issuer.identity.entity.IdentityVerification;
import ma.cartati.issuer.identity.enums.IdentityStatus;
import ma.cartati.issuer.identity.repository.IdentityVerificationRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(prefix = "issuer.card.crypto", name = "enabled", havingValue = "true")
public class CardIssuanceService {

    private static final int POLICY_REVISION = 1;
    private static final Currency MAD = Currency.getInstance("MAD");

    private final AccountOpeningAccess access;
    private final FundingSourceRepository sources;
    private final IdentityVerificationRepository identities;
    private final CardLimitPolicyRepository policies;
    private final CardPanAttribution attribution;
    private final IdempotencyService idempotency;
    private final AuditEventWriter audit;
    private final CardVerificationService verification;
    private final PrepaidBalanceRepository balances;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final int classicValidityYears;

    public CardIssuanceService(AccountOpeningAccess access, FundingSourceRepository sources,
            IdentityVerificationRepository identities, CardLimitPolicyRepository policies, CardPanAttribution attribution,
            IdempotencyService idempotency, AuditEventWriter audit, CardVerificationService verification,
            PrepaidBalanceRepository balances, ObjectMapper mapper,
            @Qualifier("bankAccountClock") Clock clock,
            @Value("${issuer.card.classic.validity-years:5}") int classicValidityYears) {
        if (classicValidityYears < 1) {
            throw new IllegalArgumentException("Invalid classic card validity");
        }
        this.access = access;
        this.sources = sources;
        this.identities = identities;
        this.policies = policies;
        this.attribution = attribution;
        this.idempotency = idempotency;
        this.audit = audit;
        this.verification = verification;
        this.balances = balances;
        this.mapper = mapper;
        this.clock = clock;
        this.classicValidityYears = classicValidityYears;
    }

    @Transactional(propagation = Propagation.NEVER)
    public IssuedCard issueClassic(UUID accountId, String key) {
        // Account ID is payload, so reusing a key for another account conflicts.
        var request = new Request(actor("AGENT").id().toString(), "CARD_CLASSIC_ISSUANCE", "ISSUANCE", key,
                "accountId=" + accountId, clock.instant());
        var historical = idempotency.replay(request);
        if (historical.isPresent()) {
            return restore(historical.orElseThrow());
        }

        UUID holder = account(sources.findById(accountId).orElse(null)).getHolderId();
        requireActiveClient(holder);

        try {
            return restore(attribution.executeIdempotent(request, attempt -> {
                var account = account(sources.findByIdForUpdate(accountId).orElse(null));
                if (!holder.equals(account.getHolderId())) {
                    throw new CardIssuanceException(CardIssuanceException.Reason.ACCOUNT_NOT_FOUND);
                }
                if (!account.isActive()) {
                    throw new CardIssuanceException(CardIssuanceException.Reason.ACCOUNT_NOT_ACTIVE);
                }
                if (identities.findByClientId(holder).filter(IdentityVerification::isVerified).isEmpty()) {
                    throw new CardIssuanceException(CardIssuanceException.Reason.IDENTITY_NOT_VERIFIED);
                }
                var policy = policies.findByTypeAndIdentificationLevelAndRevision(
                        CardType.CLASSIC, null, POLICY_REVISION).orElseThrow(CardIssuanceService::unavailable);
                var issuedAt = clock.instant();
                var expiration = YearMonth.from(issuedAt.atOffset(ZoneOffset.UTC))
                        .plusYears(classicValidityYears).atEndOfMonth();
                var card = attempt.assign(last4 -> new ClassicCard(account, last4, issuedAt, expiration, policy));
                return complete(card, accountId);
            }));
        } catch (IllegalStateException failure) {
            throw unavailable();
        }
    }

    @Transactional(propagation = Propagation.NEVER)
    public IssuedCard issuePrepaid(UUID holder, IdentificationLevel requestedLevel, String key) {
        var request = new Request(actor("AGENT").id().toString(), "CARD_PREPAID_ISSUANCE", "ISSUANCE", key,
                "clientId=" + holder + ";identificationLevel=" + requestedLevel.name(), clock.instant());
        var historical = idempotency.replay(request);
        if (historical.isPresent()) {
            return restore(historical.orElseThrow());
        }
        requireActiveClient(holder);
        try {
            return restore(attribution.executeIdempotent(request, attempt -> {
                var level = prepaidLevel(holder);
                if (level != requestedLevel) {
                    throw new CardIssuanceException(CardIssuanceException.Reason.INVALID_REQUEST);
                }
                var policy = policies.findByTypeAndIdentificationLevelAndRevision(
                        CardType.PREPAID, level, POLICY_REVISION).orElseThrow(CardIssuanceService::unavailable);
                var balance = balances.save(new PrepaidBalance(holder));
                var issuedAt = clock.instant();
                var expiration = YearMonth.from(issuedAt.atOffset(ZoneOffset.UTC)).plusYears(5).atEndOfMonth();
                PrepaidCard card;
                try {
                    card = attempt.assign(last4 -> new PrepaidCard(balance, level, last4, issuedAt, expiration, policy));
                } catch (DataIntegrityViolationException | PersistenceException failure) {
                    if (UniqueConstraint.OPEN_PREPAID_HOLDER.matches(failure)) {
                        throw new CardIssuanceException(CardIssuanceException.Reason.PREPAID_CARD_ALREADY_EXISTS);
                    }
                    throw failure;
                }
                return complete(card, null);
            }));
        } catch (IllegalStateException failure) {
            throw unavailable();
        }
    }

    private IdentificationLevel prepaidLevel(UUID holder) {
        return switch (identities.findByClientId(holder).map(IdentityVerification::getStatus)
                .orElse(IdentityStatus.UNVERIFIED)) {
            case UNVERIFIED -> IdentificationLevel.ANONYMOUS;
            case VERIFIED -> IdentificationLevel.VERIFIED;
            case REJECTED -> throw new CardIssuanceException(CardIssuanceException.Reason.IDENTITY_REJECTED);
        };
    }

    @Transactional(propagation = Propagation.NEVER)
    public IssuedCard issueVirtual(UUID accountId, long maxAmount, boolean singleUse,
            Instant expiresAt, String merchant, String key) {
        var client = actor("CLIENT");
        if (!"ACTIVE".equals(client.status())) {
            throw new CardIssuanceException(CardIssuanceException.Reason.CLIENT_NOT_ACTIVE);
        }
        if (maxAmount <= 0 || expiresAt == null || (merchant != null && merchant.isBlank())) {
            throw invalidVirtual();
        }
        var intent = new VirtualIntent(accountId, maxAmount, singleUse, expiresAt, merchant);
        try {
            var request = new Request(client.id().toString(), "CARD_VIRTUAL_ISSUANCE", "ISSUANCE", key,
                    mapper.writeValueAsString(intent), clock.instant());
            var historical = idempotency.replay(request);
            if (historical.isPresent()) {
                return restore(historical.orElseThrow());
            }
            return restore(attribution.executeIdempotent(request, attempt -> issueVirtualLocked(client.id(), intent, attempt)));
        } catch (JsonProcessingException | IllegalStateException failure) {
            throw unavailable();
        }
    }

    private Response issueVirtualLocked(UUID client, VirtualIntent intent, CardPanAttribution.Attempt attempt) {
        var account = account(sources.findByIdForUpdate(intent.accountId()).orElse(null));
        if (!client.equals(account.getHolderId())) {
            throw new CardIssuanceException(CardIssuanceException.Reason.ACCOUNT_NOT_FOUND);
        }
        if (!account.isActive() || !MAD.equals(account.getCurrency())) {
            throw new CardIssuanceException(CardIssuanceException.Reason.ACCOUNT_NOT_ACTIVE);
        }
        if (identities.findByClientId(client).filter(IdentityVerification::isVerified).isEmpty()) {
            throw new CardIssuanceException(CardIssuanceException.Reason.IDENTITY_NOT_VERIFIED);
        }
        var policy = policies.findByTypeAndIdentificationLevelAndRevision(
                CardType.VIRTUAL, null, POLICY_REVISION).orElseThrow(CardIssuanceService::unavailable);
        var issuedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var expiry = intent.expiresAt().truncatedTo(ChronoUnit.MICROS);
        var budget = BigDecimal.valueOf(intent.maxAmount(), 2);
        if (!expiry.isAfter(issuedAt) || intent.expiresAt().isAfter(issuedAt.plus(VirtualCard.MAX_VALIDITY))
                || budget.compareTo(policy.getVirtualBudgetMax()) > 0) {
            throw invalidVirtual();
        }
        if (budget.compareTo(account.getAvailableBalance()) > 0) {
            throw new CardIssuanceException(CardIssuanceException.Reason.VIRTUAL_BUDGET_EXCEEDS_AVAILABLE_BALANCE);
        }
        var card = attempt.assign(last4 -> new VirtualCard(account, client, last4, issuedAt,
                LocalDate.ofInstant(expiry, ZoneOffset.UTC), policy, expiry, budget, intent.singleUse(), intent.merchant()));
        return complete(card, account.getId());
    }

    private static CardIssuanceException invalidVirtual() {
        return new CardIssuanceException(CardIssuanceException.Reason.INVALID_VIRTUAL_REQUEST);
    }

    private record VirtualIntent(UUID accountId, long maxAmount, boolean singleUse, Instant expiresAt, String merchant) {}

    private AccountOpeningAccess.Actor actor(String role) {
        var actor = access.authenticatedActor().orElseThrow(
                () -> new AuthenticationCredentialsNotFoundException("Authenticated actor required"));
        if (!role.equals(actor.role())) {
            throw new AccessDeniedException("Role not allowed for card issuance");
        }
        return actor;
    }

    private void requireActiveClient(UUID holder) {
        var target = access.findTarget(holder).filter(user -> "CLIENT".equals(user.role()))
                .orElseThrow(() -> new CardIssuanceException(CardIssuanceException.Reason.CLIENT_NOT_FOUND));
        if (!"ACTIVE".equals(target.status())) {
            throw new CardIssuanceException(CardIssuanceException.Reason.CLIENT_NOT_ACTIVE);
        }
    }

    private Response complete(Card card, UUID accountId) {
        verification.bindForIssuance(card.getId());
        audit.recordCardIssuance(card.getId());
        return snapshot(IssuedCard.from(card, accountId));
    }

    private static BankAccount account(FundingSource source) {
        if (source instanceof BankAccount account) {
            return account;
        }
        throw new CardIssuanceException(CardIssuanceException.Reason.ACCOUNT_NOT_FOUND);
    }

    private Response snapshot(IssuedCard card) {
        try {
            return new Response(201, mapper.writeValueAsString(card));
        } catch (JsonProcessingException failure) {
            throw unavailable();
        }
    }

    private IssuedCard restore(Response response) {
        try {
            return mapper.readValue(response.snapshot(), IssuedCard.class);
        } catch (JsonProcessingException failure) {
            throw unavailable();
        }
    }

    private static CardIssuanceException unavailable() {
        return new CardIssuanceException(CardIssuanceException.Reason.CARD_ISSUANCE_UNAVAILABLE);
    }
}
