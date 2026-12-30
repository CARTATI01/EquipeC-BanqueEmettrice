package ma.cartati.issuer.payment.repository;

import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.payment.entity.Refund;
import org.springframework.data.repository.Repository;

public interface RefundRepository extends Repository<Refund, UUID> {
    Refund save(Refund record);
    Optional<Refund> findByPaymentTransactionIdAndRefundId(UUID paymentTransactionId, String refundId);
}
