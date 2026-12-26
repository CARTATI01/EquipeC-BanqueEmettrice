package ma.cartati.issuer.card.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import javax.crypto.KeyGenerator;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class PanProtectionTests {
    private static final byte[] FIXTURE = "0000000000000000".getBytes(StandardCharsets.US_ASCII);
    private final AtomicLong sequence = new AtomicLong();
    private final PanProtection protection = new PanProtection(version ->
            ByteBuffer.allocate(12).putLong(sequence.incrementAndGet()).array());

    @Test
    void encryptsWithDistinctNoncesAndAuthenticatesCardAndVersion() throws Exception {
        var generator = KeyGenerator.getInstance("AES");
        generator.init(256);
        var key = generator.generateKey();
        var id = UUID.randomUUID();
        var encrypted = protection.encrypt(id, FIXTURE, "test-1", key);
        var next = protection.encrypt(id, FIXTURE, "test-1", key);
        assertThat(next.nonce()).isNotEqualTo(encrypted.nonce());
        assertThat(next.ciphertextAndTag()).isNotEqualTo(encrypted.ciphertextAndTag());
        assertThat(protection.decrypt(id, encrypted, key)).isEqualTo(FIXTURE);
        var damaged = encrypted.ciphertextAndTag();
        damaged[0] ^= 1;
        assertThat(protection.decrypt(id, encrypted, key)).isEqualTo(FIXTURE);
        for (var invalid : java.util.List.of(new PanCiphertext("test-1", encrypted.nonce(), damaged),
                new PanCiphertext("test-2", encrypted.nonce(), encrypted.ciphertextAndTag()))) {
            assertThatThrownBy(() -> protection.decrypt(id, invalid, key))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("Card data authentication failed").hasNoCause();
        }
        assertThatThrownBy(() -> protection.decrypt(UUID.randomUUID(), encrypted, key))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Card data authentication failed");
        assertThat(encrypted.toString()).isEqualTo("PanCiphertext[redacted]");
    }

    @Test
    void fingerprintsTheWholeValueUnderADedicatedKey() throws Exception {
        var generator = KeyGenerator.getInstance("HmacSHA256");
        generator.init(256);
        var key = generator.generateKey();
        byte[] edited = FIXTURE.clone();
        edited[0] = '1';
        byte[] original = PanProtection.fingerprint(FIXTURE, key);
        assertThat(PanProtection.fingerprint(FIXTURE, key)).isEqualTo(original);
        assertThat(PanProtection.fingerprint(edited, key)).isNotEqualTo(original);
        assertThat(PanProtection.fingerprint(FIXTURE, generator.generateKey())).isNotEqualTo(original);
        assertThatThrownBy(() -> PanProtection.fingerprint(FIXTURE, new SecretKeySpec(new byte[32], "AES")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
