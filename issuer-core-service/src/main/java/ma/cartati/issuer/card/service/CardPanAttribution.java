package ma.cartati.issuer.card.service;

import jakarta.persistence.PersistenceException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import java.util.function.Function;
import ma.cartati.issuer.card.entity.Card;
import ma.cartati.issuer.card.repository.CardPanRepository;
import ma.cartati.issuer.card.security.PanCryptography;
import ma.cartati.issuer.common.UniqueConstraint;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

public final class CardPanAttribution {

    private static final int MAX_ATTEMPTS = 10;

    private final PanGenerator generator;
    private final PanCryptography cryptography;
    private final CardPanRepository repository;
    private final TransactionTemplate transaction;
    private final Semaphore concurrentAttempts;

    public CardPanAttribution(PanGenerator generator, PanCryptography cryptography,
            CardPanRepository repository, PlatformTransactionManager manager, int poolSize) {
        if (poolSize < 2) {
            throw new IllegalArgumentException("Card PAN attribution requires at least two connections");
        }
        this.generator = generator;
        this.cryptography = cryptography;
        this.repository = repository;
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        concurrentAttempts = new Semaphore(poolSize / 2);
    }

    /**
     * The work is retried after a PAN collision. Check idempotent replay before assigning a PAN.
     * All writes must join this transaction and external effects must run after commit.
     */
    public <T> T execute(Function<Attempt, T> work) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Card PAN attribution requires an independent transaction boundary");
        }
        if (!concurrentAttempts.tryAcquire()) {
            throw new IllegalStateException("Card PAN attribution capacity unavailable");
        }
        try {
            for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
                try {
                    return transaction.execute(status -> {
                        var current = new TransactionAttempt();
                        try {
                            return work.apply(current);
                        } finally {
                            current.available = false;
                        }
                    });
                } catch (FingerprintCollision collision) {
                    // TransactionTemplate has already rolled back this attempt.
                } catch (DataAccessException | PersistenceException | TransactionException failure) {
                    throw new IllegalStateException("Card PAN attribution persistence failed");
                }
            }
            throw new IllegalStateException("Card PAN attribution exhausted");
        } finally {
            concurrentAttempts.release();
        }
    }

    @FunctionalInterface
    public interface Attempt {
        <C extends Card> C assign(Function<String, C> createCard);
    }

    private final class TransactionAttempt implements Attempt {

        private boolean available = true;

        @Override
        public <C extends Card> C assign(Function<String, C> createCard) {
            if (!available || !TransactionSynchronizationManager.isActualTransactionActive()) {
                throw new IllegalStateException("Card PAN assignment unavailable outside its active attempt");
            }
            available = false;
            cryptography.requireIssuanceAdmission();
            byte[] candidate = generator.generateCandidateBytes();
            try {
                String last4 = new String(candidate, 12, 4, StandardCharsets.US_ASCII);
                C card = Objects.requireNonNull(createCard.apply(last4));
                if (!card.getMaskedPan().equals("************" + last4)) {
                    throw new IllegalStateException("Card PAN metadata mismatch");
                }
                var protectedPan = cryptography.prepare(card.getId(), candidate);
                repository.insertCard(card);
                repository.flush();
                repository.insertProtection(protectedPan.protection());
                repository.flush();
                try {
                    protectedPan.fingerprints().forEach(repository::insertFingerprint);
                    repository.flush();
                } catch (DataAccessException | PersistenceException failure) {
                    if (UniqueConstraint.CARD_PAN_FINGERPRINT.matches(failure)) {
                        throw new FingerprintCollision();
                    }
                    throw failure;
                }
                return card;
            } finally {
                Arrays.fill(candidate, (byte) 0);
            }
        }
    }

    private static final class FingerprintCollision extends RuntimeException {
        private FingerprintCollision() {
            super(null, null, false, false);
        }
    }
}
