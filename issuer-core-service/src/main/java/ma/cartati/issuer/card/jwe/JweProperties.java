package ma.cartati.issuer.card.jwe;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("issuer.card.jwe")
record JweProperties(String activeKid, Map<String, KeyFile> keys) {
    record KeyFile(Path privateKeyFile, Instant expiresAt, Instant decryptUntil) {}
}
