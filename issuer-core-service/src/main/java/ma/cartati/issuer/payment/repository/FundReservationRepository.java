package ma.cartati.issuer.payment.repository;

import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.payment.entity.FundReservation;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.repository.Repository;

public interface FundReservationRepository extends Repository<FundReservation, UUID> {
    FundReservation save(FundReservation record);
    Optional<FundReservation> findByPaymentTransactionId(UUID paymentTransactionId);

    @Query("""
            select count(r) from FundReservation r, PaymentTransaction p
            where p.id = r.paymentTransactionId and p.cardId = :cardId
              and r.status <> ma.cartati.issuer.payment.enums.ReservationStatus.RELEASED
            """)
    long countUnreleasedForCard(@Param("cardId") UUID cardId);
}
