package ma.cartati.issuer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("test")
class IssuerCoreApplicationTests extends IsolatedH2IntegrationTest {

    @Autowired
    private FundingSourceRepository fundingSources;

    @Test
    void contextLoads() {
    }

    @Test
    @Transactional
    void fundingSourceLookupsReturnEmptyForAnUnknownId() {
        UUID id = UUID.randomUUID();
        assertThat(fundingSources.findById(id)).isEmpty();
        assertThat(fundingSources.findByIdForUpdate(id)).isEmpty();
    }

    @Test
    void fundingSourceWriteLockRequiresAnExistingTransaction() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> fundingSources.findByIdForUpdate(id))
                .isInstanceOf(IllegalTransactionStateException.class);
    }
}
