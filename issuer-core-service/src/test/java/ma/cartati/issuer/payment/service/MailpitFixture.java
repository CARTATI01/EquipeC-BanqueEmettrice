package ma.cartati.issuer.payment.service;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.springframework.mail.javamail.JavaMailSenderImpl;

public final class MailpitFixture extends GenericContainer<MailpitFixture> {
    public MailpitFixture() {
        super("axllent/mailpit:v1.27.8");
        withExposedPorts(1025, 8025);
        withEnv("MP_MAX_AGE", "1h");
        withEnv("MP_QUIET", "true");
        withEnv("MP_DISABLE_VERSION_CHECK", "true");
        waitingFor(Wait.forHttp("/api/v1/messages").forPort(8025));
    }

    public OtpDeliveryService sender() throws jakarta.mail.MessagingException {
        // Wait for a complete SMTP handshake before sending the one and only OTP.
        var probe = new JavaMailSenderImpl();
        probe.setHost(getHost());
        probe.setPort(getMappedPort(1025));
        probe.getJavaMailProperties().setProperty("mail.smtp.connectiontimeout", "10000");
        probe.getJavaMailProperties().setProperty("mail.smtp.timeout", "10000");
        probe.testConnection();
        return new EmailOtpDeliveryService(getHost(), getMappedPort(1025));
    }

    private RestClient api() {
        return RestClient.create("http://" + getHost() + ":" + getMappedPort(8025));
    }

    public JsonNode messages() {
        return api().get().uri("/api/v1/messages").retrieve().body(JsonNode.class).path("messages");
    }

    public String body(JsonNode message) {
        return api().get().uri("/api/v1/message/{id}", message.path("ID").asText())
                .retrieve().body(JsonNode.class).path("Text").asText();
    }
}
