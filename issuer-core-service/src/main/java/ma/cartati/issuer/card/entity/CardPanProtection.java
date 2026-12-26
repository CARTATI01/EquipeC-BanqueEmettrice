package ma.cartati.issuer.card.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.issuer.card.security.PanCiphertext;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "card_pan_protections")
public class CardPanProtection {

    @Id
    @Column(name = "card_id")
    private UUID cardId;

    @Column(name = "format_version", nullable = false)
    private int formatVersion;

    @JsonIgnore
    @Column(name = "aes_key_id", nullable = false)
    private String aesKeyId;

    @JsonIgnore
    @Column(nullable = false)
    private byte[] nonce;

    @JsonIgnore
    @Column(name = "ciphertext_and_tag", nullable = false)
    private byte[] ciphertextAndTag;

    protected CardPanProtection() {
    }

    public CardPanProtection(UUID cardId, PanCiphertext protectedPan) {
        this.cardId = Objects.requireNonNull(cardId);
        this.formatVersion = 1;
        this.aesKeyId = protectedPan.keyVersion();
        this.nonce = protectedPan.nonce();
        this.ciphertextAndTag = protectedPan.ciphertextAndTag();
        if (ciphertextAndTag.length != 32) {
            throw new IllegalArgumentException("Invalid protected PAN format");
        }
    }
}
