package ma.cartati.issuer;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
@ActiveProfiles("test")
class IssuerCoreApplicationTests extends IsolatedH2IntegrationTest {

    @Test
    void contextLoads() {
    }
}
