package ma.cartati.issuer.payment.repository;

import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.payment.entity.OtpChallenge;
import org.springframework.data.repository.Repository;

public interface OtpChallengeRepository extends Repository<OtpChallenge, UUID> {
    OtpChallenge save(OtpChallenge record);
    OtpChallenge saveAndFlush(OtpChallenge record);
    Optional<OtpChallenge> findByPaymentTransactionId(UUID paymentTransactionId);
}
