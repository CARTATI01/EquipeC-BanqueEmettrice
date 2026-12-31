package ma.cartati.issuer.payment.service;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

@EnabledIfSystemProperty(named = "cfl77.mailpit.tests", matches = "true")
class PaymentMailpitTests {
    @Test
    void deliversToFictitiousHolderWithExpiry() throws jakarta.mail.MessagingException {
        try (var inbox = new MailpitFixture()) {
            inbox.start();
            var delivery = inbox.sender();
            var holder = UUID.randomUUID();
            var expiry = Instant.now().plusSeconds(180);
            var code = "012345".toCharArray();
            delivery.send(holder, UUID.randomUUID(), code, expiry);
            var first = inbox.messages().path(0);
            assertTrue(first.at("/To/0/Address").asText().equals(holder + "@example.test"));
            var body = inbox.body(first);
            assertTrue(body.contains(new String(code)) && body.contains(expiry.toString()));
        }
    }
}
