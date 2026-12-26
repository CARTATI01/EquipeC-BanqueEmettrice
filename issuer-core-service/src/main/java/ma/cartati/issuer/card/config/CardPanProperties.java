package ma.cartati.issuer.card.config;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "issuer.card")
public record CardPanProperties(
        @NotNull @Pattern(regexp = "[0-9]{8}", message = "must contain exactly eight ASCII digits") String bin) {
}
