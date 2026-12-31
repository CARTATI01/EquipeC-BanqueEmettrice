package ma.cartati.issuer.payment.service;

import java.time.Instant;
import java.util.UUID;

/** Trusted adapter. Deliver synchronously or throw. Never retain or log the borrowed code. */
@FunctionalInterface
public interface OtpDeliveryService {
    void send(UUID holderId, UUID paymentId, char[] code, Instant expiresAt);
}
