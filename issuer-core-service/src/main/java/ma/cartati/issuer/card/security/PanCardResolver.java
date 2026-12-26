package ma.cartati.issuer.card.security;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import ma.cartati.issuer.card.entity.Card;
import ma.cartati.issuer.card.entity.VirtualCard;
import ma.cartati.issuer.card.enums.CardStatus;
import ma.cartati.issuer.card.enums.CardType;
import ma.cartati.issuer.card.repository.CardRepository;
import ma.cartati.issuer.card.service.PanLuhn;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/** Internal resolver. Assembly requires a verified key source. */
public final class PanCardResolver {

    private final JdbcTemplate jdbc;
    private final CardRepository cards;
    private final VerifiedPanHmacKeys keys;
    private final Consumer<UUID> verifyAes;
    private final UUID generation;
    private final TransactionTemplate transaction;

    public PanCardResolver(JdbcTemplate jdbc, CardRepository cards, VerifiedPanHmacKeys keys, Consumer<UUID> verifyAes,
            UUID generation, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.cards = cards;
        this.keys = keys;
        this.verifyAes = Objects.requireNonNull(verifyAes);
        this.generation = Objects.requireNonNull(generation);
        this.transaction = new TransactionTemplate(transactions);
    }

    /**
     * Consumes and clears the input buffer. Empty means no matching alias.
     * Call before the authorization transaction and recheck mutable state under its locks.
     */
    public Optional<ResolvedCard> resolve(byte[] pan) {
        try {
            if (!PanLuhn.isValidAscii(pan)) {
                throw failure(Reason.INVALID_PAN);
            }
            return transaction.execute(status -> lookup(pan));
        } catch (DataAccessException | jakarta.persistence.PersistenceException | TransactionException unavailable) {
            throw failure(Reason.LOOKUP_UNAVAILABLE);
        } finally {
            if (pan != null) {
                Arrays.fill(pan, (byte) 0);
            }
        }
    }

    private Optional<ResolvedCard> lookup(byte[] pan) {
        var policies = jdbc.query("""
                SELECT generation, aes_key_id, hmac_primary_id, hmac_secondary_id FROM public.lock_pan_crypto_policy()
                """, (row, index) -> new Policy(row.getObject("generation", UUID.class),
                row.getObject("aes_key_id", UUID.class),
                row.getObject("hmac_primary_id", UUID.class), row.getObject("hmac_secondary_id", UUID.class)));
        if (policies.isEmpty()) {
            throw failure(Reason.POLICY_UNAVAILABLE);
        }
        var policy = policies.getFirst();
        if (!generation.equals(policy.generation())) {
            throw failure(Reason.STALE_CONFIGURATION);
        }
        try {
            verifyAes.accept(policy.aes());
        } catch (RuntimeException unavailable) {
            throw failure(Reason.KEY_UNAVAILABLE);
        }

        byte[] primary = fingerprint(pan, policy.primary());
        byte[] secondary = null;
        try {
            if (policy.secondary() != null) {
                secondary = fingerprint(pan, policy.secondary());
            }
            var match = jdbc.queryForObject("""
                    SELECT public.find_card_id_by_pan_fingerprint(?, ?) AS primary_card,
                           public.find_card_id_by_pan_fingerprint(?, ?) AS secondary_card
                    """, (row, index) -> new Match(row.getObject("primary_card", UUID.class),
                    row.getObject("secondary_card", UUID.class)),
                    policy.primary(), primary, policy.secondary(), secondary);
            if (match == null) {
                throw failure(Reason.LOOKUP_UNAVAILABLE);
            }
            if (match.secondary() != null && match.primary() == null) {
                throw failure(Reason.REQUIRED_ALIAS_MISSING);
            }
            if (match.secondary() != null && !match.secondary().equals(match.primary())) {
                throw failure(Reason.INCONSISTENT_ALIASES);
            }
            if (match.primary() == null) {
                return Optional.empty();
            }
            return Optional.of(cards.findById(match.primary()).map(PanCardResolver::snapshot)
                    .orElseThrow(() -> failure(Reason.INCONSISTENT_ALIASES)));
        } finally {
            Arrays.fill(primary, (byte) 0);
            if (secondary != null) {
                Arrays.fill(secondary, (byte) 0);
            }
        }
    }

    private byte[] fingerprint(byte[] pan, UUID version) {
        try {
            return PanProtection.fingerprint(pan, keys.findVerified(version).orElseThrow());
        } catch (RuntimeException unavailable) {
            throw failure(Reason.KEY_UNAVAILABLE);
        }
    }

    private static ResolvedCard snapshot(Card card) {
        VirtualRestrictions restrictions = card instanceof VirtualCard virtual
                ? new VirtualRestrictions(virtual.getExpiresAt(), virtual.getMaxAmount(),
                        virtual.isSingleUse(), virtual.getAllowedMerchantId()) : null;
        return new ResolvedCard(card.getId(), card.getType(), card.getStatus(), card.getExpirationDate(),
                card.getFundingSourceId(), card.getPolicy().getId(), Optional.ofNullable(restrictions));
    }

    private static ResolutionFailure failure(Reason reason) {
        return new ResolutionFailure(reason);
    }

    private record Policy(UUID generation, UUID aes, UUID primary, UUID secondary) {}
    private record Match(UUID primary, UUID secondary) {}

    public record ResolvedCard(UUID cardId, CardType type, CardStatus status, LocalDate expirationDate,
                               UUID fundingSourceId, UUID policyId, Optional<VirtualRestrictions> virtual) {}

    public record VirtualRestrictions(Instant expiresAt, BigDecimal maxAmount, boolean singleUse,
                                      String allowedMerchantId) {
        public boolean permitsMerchant(String merchantId) {
            return allowedMerchantId == null || allowedMerchantId.equals(merchantId);
        }
    }

    public enum Reason {
        INVALID_PAN, POLICY_UNAVAILABLE, KEY_UNAVAILABLE, STALE_CONFIGURATION,
        REQUIRED_ALIAS_MISSING, INCONSISTENT_ALIASES, LOOKUP_UNAVAILABLE
    }

    public static final class ResolutionFailure extends RuntimeException {
        private final Reason reason;

        private ResolutionFailure(Reason reason) {
            super("PAN resolution failed: " + reason);
            this.reason = reason;
        }

        public Reason reason() {
            return reason;
        }
    }
}
