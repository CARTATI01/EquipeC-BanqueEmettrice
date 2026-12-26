package ma.cartati.issuer.card.security;

import java.util.Objects;

public record PanCiphertext(String keyVersion, byte[] nonce, byte[] ciphertextAndTag) {
    public PanCiphertext {
        if (Objects.requireNonNull(keyVersion, "key version").isBlank()
                || nonce == null || nonce.length != 12 || ciphertextAndTag == null || ciphertextAndTag.length <= 16) {
            throw new IllegalArgumentException("Invalid encrypted card data");
        }
        nonce = nonce.clone();
        ciphertextAndTag = ciphertextAndTag.clone();
    }

    @Override
    public byte[] nonce() { return nonce.clone(); }
    @Override
    public byte[] ciphertextAndTag() { return ciphertextAndTag.clone(); }
    @Override
    public String toString() { return "PanCiphertext[redacted]"; }
}
