package ma.cartati.issuer.payment.repository;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.payment.entity.PaymentTransaction;
import ma.cartati.issuer.payment.enums.PaymentStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface PaymentTransactionRepository extends Repository<PaymentTransaction, UUID> {
    PaymentTransaction save(PaymentTransaction payment);
    Optional<PaymentTransaction> findById(UUID id);
    Optional<PaymentTransaction> findByTransactionId(String transactionId);

    /** Serialize competing requests even before the payment row exists, independently of the funding source. */
    @Query(value = "SELECT 1 FROM pg_catalog.pg_advisory_xact_lock(76, pg_catalog.hashtext(:transactionId))",
            nativeQuery = true)
    int lockTransactionId(@Param("transactionId") String transactionId);

    // Resolve only the identifier. The authorization must load the card under the source lock.
    @Query("select c.id from Card c where c.cardReference = :reference")
    Optional<UUID> findWalletCardId(@Param("reference") UUID reference);

    // Scope the historical response to the authenticated Switch, including pre-wallet authorizations.
    @Query(value = """
            SELECT response_snapshot FROM idempotency_records
            WHERE actor_id = :actor AND operation_type = 'PAYMENT_AUTHORIZATION'
              AND resource_key = 'payments' AND response_status = 200
              AND CASE WHEN operation_type = 'PAYMENT_AUTHORIZATION'
                       THEN jsonb_extract_path_text(CAST(response_snapshot AS jsonb), 'transactionId')
                  END = :transactionId
            ORDER BY created_at, id LIMIT 1
            """, nativeQuery = true)
    Optional<String> findAuthorizationSnapshot(@Param("actor") String actor,
                                                @Param("transactionId") String transactionId);

    @Query("select p.fundingSourceId from PaymentTransaction p where p.transactionId = :transactionId")
    Optional<UUID> findFundingSourceIdByTransactionId(@Param("transactionId") String transactionId);

    // Sum once per purchase. Clamp refunds per capture so they cannot offset another purchase.
    @Query(value = """
            SELECT COALESCE(SUM(CASE
                WHEN p.status IN ('CAPTUREE', 'REMBOURSEE') THEN
                    GREATEST(0, p.amount - COALESCE((
                        SELECT SUM(f.amount) FROM refunds f WHERE f.payment_transaction_id = p.id
                    ), 0))
                ELSE p.amount END), 0)
            FROM payment_transactions p
            LEFT JOIN fund_reservations r ON r.payment_transaction_id = p.id
            WHERE p.card_id = :card AND
                (p.status IN ('AUTORISEE', 'CAPTUREE', 'REMBOURSEE') OR r.status = 'ACTIVE')
            """, nativeQuery = true)
    BigDecimal committedVirtualBudget(@Param("card") UUID card);

    Page<PaymentTransaction> findByCardIdOrderByCreatedAtDescIdDesc(UUID cardId, Pageable pageable);
    boolean existsByFundingSourceIdAndStatusIn(UUID fundingSourceId, Collection<PaymentStatus> statuses);
    boolean existsByCardIdAndStatusIn(UUID cardId, Collection<PaymentStatus> statuses);
}
