package ma.cartati.issuer.exception;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.Instant;
import org.springframework.http.HttpStatus;

public record ApiError(String code, String message, @JsonFormat(shape = JsonFormat.Shape.STRING) Instant timestamp) {

    public static ApiError of(String code, String message) {
        return new ApiError(code, message, Instant.now());
    }

    public static ApiError securityOrAvailability(HttpStatus status) {
        return switch (status) {
            case UNAUTHORIZED -> of("AUTHENTICATION_REQUIRED", "Authentification requise");
            case FORBIDDEN -> of("ACCESS_DENIED", "Accès interdit");
            case SERVICE_UNAVAILABLE -> of("USER_SERVICE_UNAVAILABLE", "User Service indisponible");
            default -> throw new IllegalArgumentException("Unsupported authentication or availability status");
        };
    }
}
