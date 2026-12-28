package ma.cartati.issuer.card.security;

import java.security.MessageDigest;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.card.service.PanLuhn;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Issuer-only verification. Authorization must apply distributed attempt limits before calling. */
public class CardVerificationService {

    private final JdbcTemplate jdbc;
    private final String environment;
    private final ObjectProvider<PanCardResolver> resolver;
    private final CryptographicProvider provider;

    CardVerificationService(JdbcTemplate jdbc, String environment, ObjectProvider<PanCardResolver> resolver,
            CryptographicProvider provider) {
        this.jdbc = jdbc;
        this.environment = environment;
        this.resolver = resolver;
        this.provider = provider;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void bindForIssuance(UUID cardId) {
        try {
            UUID version = jdbc.queryForObject("SELECT public.bind_card_cvv_version(?, ?)",
                    UUID.class, cardId, environment);
            if (version == null) {
                throw unavailable();
            }
            provider.validate(version);
        } catch (DataAccessException failure) {
            throw unavailable();
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public byte[] generateForReveal(UUID cardId, byte[] pan, YearMonth expiration) {
        if (!PanLuhn.isValidAscii(pan) || expiration == null) {
            throw unavailable();
        }
        UUID version = jdbc.queryForObject("SELECT key_id FROM public.card_cvv_versions WHERE card_id = ?",
                UUID.class, cardId);
        if (version == null) {
            throw unavailable();
        }
        return provider.generate(version, pan, expiration);
    }

    /** Consumes both input buffers. Invoke before the authorization transaction. */
    public Optional<UUID> verify(byte[] pan, YearMonth expiration, byte[] supplied) {
        byte[] expected = null;
        try {
            if (!PanLuhn.isValidAscii(pan) || !validCode(supplied) || expiration == null) {
                return Optional.empty();
            }
            var lookup = resolver.getIfAvailable();
            if (lookup == null) {
                throw unavailable();
            }
            var card = lookup.resolve(pan.clone());
            if (card.isEmpty() || !expiration.equals(YearMonth.from(card.get().expirationDate()))) {
                return Optional.empty();
            }
            UUID cardId = card.get().cardId();
            var versions = jdbc.query("SELECT key_id FROM public.card_cvv_versions WHERE card_id = ?",
                    (row, index) -> row.getObject(1, UUID.class), cardId);
            if (versions.isEmpty()) {
                return Optional.empty();
            }
            expected = provider.generate(versions.getFirst(), pan, expiration);
            return MessageDigest.isEqual(expected, supplied) ? Optional.of(cardId) : Optional.empty();
        } catch (DataAccessException | PanCardResolver.ResolutionFailure failure) {
            throw unavailable();
        } finally {
            erase(pan);
            erase(supplied);
            erase(expected);
        }
    }

    private static boolean validCode(byte[] code) {
        return code != null && code.length == 3 && digit(code[0]) && digit(code[1]) && digit(code[2]);
    }

    private static boolean digit(byte value) {
        return value >= '0' && value <= '9';
    }

    static void erase(byte[] value) {
        if (value != null) {
            Arrays.fill(value, (byte) 0);
        }
    }

    static IllegalStateException unavailable() {
        return new IllegalStateException("Card verification unavailable");
    }

    interface CryptographicProvider {
        void validate(UUID version);
        byte[] generate(UUID version, byte[] pan, YearMonth expiration);
    }
}
