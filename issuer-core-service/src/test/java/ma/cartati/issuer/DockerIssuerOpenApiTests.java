package ma.cartati.issuer;

import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

// Reuse the HTTP assertions with Docker settings and the same isolated H2 fixture.
@ActiveProfiles(profiles = {"docker", "swagger"}, inheritProfiles = false)
@TestPropertySource(properties = "issuer.core.base-url=http://localhost:8082")
class DockerIssuerOpenApiTests extends IssuerOpenApiTests {
}
