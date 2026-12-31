package ma.cartati.issuer.payment.service;

import java.time.Instant;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Service;

@Service
@Profile("docker")
@ConditionalOnProperty(name = "issuer.payment.otp.mailpit", havingValue = "true")
public class EmailOtpDeliveryService implements OtpDeliveryService {
    private final JavaMailSenderImpl sender = new JavaMailSenderImpl();

    public EmailOtpDeliveryService() {
        this("mailpit", 1025);
    }

    EmailOtpDeliveryService(String host, int port) {
        sender.setHost(host);
        sender.setPort(port);
        sender.setDefaultEncoding("UTF-8");
        var properties = sender.getJavaMailProperties();
        properties.setProperty("mail.smtp.connectiontimeout", "1000");
        properties.setProperty("mail.smtp.timeout", "1500");
        properties.setProperty("mail.smtp.writetimeout", "1000");
    }

    @Override
    public void send(UUID holderId, UUID paymentId, char[] code, Instant expiresAt) {
        var message = new SimpleMailMessage();
        message.setFrom("cartati@example.test");
        message.setTo(holderId + "@example.test");
        message.setSubject("CARTATI | Confirmation de paiement");
        message.setText("Votre code de confirmation est " + new String(code)
                + ".\nExpiration (UTC) : " + expiresAt
                + "\nNe communiquez ce code à personne.");
        try {
            sender.send(message);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Payment OTP delivery unavailable");
        }
    }
}
