package ma.cartati.issuer.payment.service;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import ma.cartati.issuer.payment.entity.OtpChallenge;
import ma.cartati.issuer.payment.entity.PaymentTransaction;
import ma.cartati.issuer.payment.enums.OtpChallengeStatus;
import ma.cartati.issuer.payment.repository.OtpChallengeRepository;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class PaymentOtpService {
    private final SecureRandom random = new SecureRandom();
    private final OtpChallengeRepository challenges;
    private final Optional<OtpDeliveryService> delivery;
    private final SecretKeySpec key;
    private final String version;
    private final Duration validity;
    private final int attempts;

    public PaymentOtpService(OtpChallengeRepository challenges, Optional<OtpDeliveryService> delivery,
                             Environment environment) {
        this.challenges = challenges;
        this.delivery = delivery;
        this.version = environment.getProperty("issuer.payment.otp.key-version", "");
        this.validity = Duration.ofSeconds(environment.getProperty("issuer.payment.otp.ttl-seconds", Long.class, 0L));
        this.attempts = environment.getProperty("issuer.payment.otp.max-attempts", Integer.class, 0);
        String encoded = environment.getProperty("issuer.payment.otp.key", "");
        this.key = encoded.isBlank() ? null : decodeKey(encoded);
    }

    private static SecretKeySpec decodeKey(String encoded) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalStateException("Invalid OTP key configuration");
        }
        try {
            if (bytes.length < 32) {
                throw new IllegalStateException("Invalid OTP key configuration");
            }
            return new SecretKeySpec(bytes, "HmacSHA256");
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    public void issue(PaymentTransaction payment, UUID holderId, Instant now) {
        if (key == null || version.isBlank() || validity.isNegative() || validity.isZero()
                || attempts < 1 || delivery.isEmpty()) {
            throw new IllegalStateException("Payment OTP unavailable");
        }
        char[] code = new char[6];
        byte[] verifier = null;
        try {
            for (int i = 0; i < code.length; i++) {
                code[i] = (char) ('0' + random.nextInt(10));
            }
            verifier = verifier(payment.getId(), code);
            var challenge = new OtpChallenge(payment, verifier, version, attempts, now, now.plus(validity));
            challenges.saveAndFlush(challenge);
            try {
                delivery.get().send(holderId, payment.getId(), code, challenge.getExpiresAt());
            } catch (RuntimeException failed) {
                throw new IllegalStateException("Payment OTP delivery unavailable");
            }
        } finally {
            Arrays.fill(code, '\0');
            if (verifier != null) {
                Arrays.fill(verifier, (byte) 0);
            }
        }
    }

    public OtpChallengeStatus check(PaymentTransaction payment, char[] code, Instant now) {
        var challenge = challenges.findByPaymentTransactionId(payment.getId()).orElseThrow(Conflict::new);
        if (challenge.getStatus() != OtpChallengeStatus.PENDING) {
            throw new Conflict();
        }
        if (key == null || !version.equals(challenge.getKeyVersion())) {
            throw new IllegalStateException("OTP key unavailable");
        }
        byte[] candidate = verifier(payment.getId(), code);
        try {
            challenge.recordAttempt(payment, candidate, now);
            return challenge.getStatus();
        } finally {
            Arrays.fill(candidate, (byte) 0);
        }
    }

    private byte[] verifier(UUID paymentId, char[] code) {
        if (code == null || code.length != 6) {
            throw new IllegalArgumentException("Invalid OTP format");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            mac.update(ByteBuffer.allocate(16).putLong(paymentId.getMostSignificantBits())
                    .putLong(paymentId.getLeastSignificantBits()).array());
            for (char digit : code) {
                if (digit < '0' || digit > '9') {
                    throw new IllegalArgumentException("Invalid OTP format");
                }
                mac.update((byte) digit);
            }
            return mac.doFinal();
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("OTP verification unavailable");
        }
    }

    public static final class Conflict extends RuntimeException {}
}
