package ma.cartati.issuer.card.security;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.YearMonth;
import java.util.UUID;
import javax.crypto.Mac;
import ma.cartati.issuer.card.service.PanLuhn;

/** CARTATI simulation only. The binary input includes a protocol domain and an ISO proleptic month. */
final class SoftwareCardVerification implements CardVerificationService.CryptographicProvider {

    private static final byte[] DOMAIN = "CARTATI/CVV/1\n".getBytes(StandardCharsets.US_ASCII);
    private final PanCryptography.KeyMaterial keys;

    SoftwareCardVerification(PanCryptography.KeyMaterial keys) {
        this.keys = keys;
    }

    @Override
    public void validate(UUID version) {
        CardVerificationService.erase(keys.read(version, "cvv"));
    }

    @Override
    public byte[] generate(UUID version, byte[] pan, YearMonth expiration) {
        if (!PanLuhn.isValidAscii(pan) || expiration == null) {
            throw new IllegalArgumentException("Invalid card verification input");
        }
        byte[] material = keys.read(version, "cvv");
        byte[] digest = null;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(PanKeyFiles.key(material, "HmacSHA256"));
            mac.update(DOMAIN);
            mac.update(pan);
            digest = mac.doFinal(ByteBuffer.allocate(Long.BYTES)
                    .putLong(expiration.getLong(java.time.temporal.ChronoField.PROLEPTIC_MONTH)).array());
            int code = (int) (Integer.toUnsignedLong(ByteBuffer.wrap(digest).getInt()) % 1000);
            return new byte[] {(byte) ('0' + code / 100), (byte) ('0' + code / 10 % 10),
                    (byte) ('0' + code % 10)};
        } catch (GeneralSecurityException failure) {
            throw CardVerificationService.unavailable();
        } finally {
            CardVerificationService.erase(material);
            CardVerificationService.erase(digest);
        }
    }
}
