package ma.cartati.issuer.account.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.account.entity.BankAccount;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

public interface BankAccountRepository extends Repository<BankAccount, UUID> {

    <S extends BankAccount> S save(S account);

    Optional<BankAccount> findById(UUID id);

    Optional<BankAccount> findByIdAndHolderId(UUID id, UUID holderId);

    Optional<BankAccount> findByAccountNumber(String accountNumber);

    List<BankAccount> findByHolderIdOrderByOpenedAtDescIdAsc(UUID holderId, Pageable pageable);
}
