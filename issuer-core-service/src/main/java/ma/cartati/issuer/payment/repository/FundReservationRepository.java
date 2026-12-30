package ma.cartati.issuer.payment.repository;

import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.payment.entity.FundReservation;
import org.springframework.data.repository.Repository;

public interface FundReservationRepository extends Repository<FundReservation, UUID> {
    FundReservation save(FundReservation record);
    Optional<FundReservation> findByPaymentTransactionId(UUID paymentTransactionId);
}
