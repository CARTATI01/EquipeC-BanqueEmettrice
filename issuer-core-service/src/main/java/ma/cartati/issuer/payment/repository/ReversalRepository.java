package ma.cartati.issuer.payment.repository;

import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.payment.entity.Reversal;
import org.springframework.data.repository.Repository;

public interface ReversalRepository extends Repository<Reversal, UUID> {
    Reversal save(Reversal record);
    Optional<Reversal> findByTransactionId(String transactionId);
}
