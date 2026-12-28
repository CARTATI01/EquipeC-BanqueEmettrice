package ma.cartati.issuer.card.jwe;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** The existing deny-all rule covers this route pending a dedicated Switch authorization policy. */
@Hidden
@RestController
@ConditionalOnProperty(name = {"issuer.card.jwe.enabled", "issuer.card.jwe.publication-enabled"}, havingValue = "true")
class CardEncryptionKeyController {
    private final CardEncryptionKeyService keys;

    CardEncryptionKeyController(CardEncryptionKeyService keys) {
        this.keys = keys;
    }

    @GetMapping("/api/card-encryption-keys/current")
    ResponseEntity<CardEncryptionKeyResponse> current() {
        try {
            var response = keys.current();
            return ResponseEntity.ok().cacheControl(CacheControl.maxAge(keys.cacheDuration(response)).cachePrivate())
                    .body(response);
        } catch (IllegalStateException failure) {
            return ResponseEntity.status(503).cacheControl(CacheControl.noStore()).build();
        }
    }
}
