package ma.cartati.issuer.card.repository;

import java.util.UUID;
import ma.cartati.issuer.card.entity.PrepaidBalance;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

public interface PrepaidBalanceRepository extends Repository<PrepaidBalance, UUID> {
    @Transactional(propagation = Propagation.MANDATORY)
    PrepaidBalance save(PrepaidBalance balance);
}
