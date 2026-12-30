package ma.cartati.issuer.payment.repository;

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

    @Query("select p.fundingSourceId from PaymentTransaction p where p.transactionId = :transactionId")
    Optional<UUID> findFundingSourceIdByTransactionId(@Param("transactionId") String transactionId);

    Page<PaymentTransaction> findByCardIdOrderByCreatedAtDescIdDesc(UUID cardId, Pageable pageable);
    boolean existsByFundingSourceIdAndStatusIn(UUID fundingSourceId, Collection<PaymentStatus> statuses);
    boolean existsByCardIdAndStatusIn(UUID cardId, Collection<PaymentStatus> statuses);
}
