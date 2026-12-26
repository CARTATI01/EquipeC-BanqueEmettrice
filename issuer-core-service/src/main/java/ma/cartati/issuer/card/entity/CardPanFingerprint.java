package ma.cartati.issuer.card.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "card_pan_fingerprints")
public class CardPanFingerprint {

    @Id
    private UUID id;

    @Column(name = "card_id", nullable = false)
    private UUID cardId;

    @JsonIgnore
    @Column(name = "hmac_key_version", nullable = false)
    private String hmacKeyVersion;

    @JsonIgnore
    @Column(nullable = false)
    private byte[] fingerprint;

    protected CardPanFingerprint() {
    }

    public CardPanFingerprint(UUID cardId, String hmacKeyVersion, byte[] fingerprint) {
        if (hmacKeyVersion == null || hmacKeyVersion.isBlank()
                || fingerprint == null || fingerprint.length != 32) {
            throw new IllegalArgumentException("Invalid PAN fingerprint");
        }
        this.id = UUID.randomUUID();
        this.cardId = Objects.requireNonNull(cardId);
        this.hmacKeyVersion = hmacKeyVersion;
        this.fingerprint = fingerprint.clone();
    }
}
