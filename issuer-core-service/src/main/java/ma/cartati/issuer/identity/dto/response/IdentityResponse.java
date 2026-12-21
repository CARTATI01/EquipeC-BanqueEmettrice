package ma.cartati.issuer.identity.dto.response;

import java.util.UUID;
import ma.cartati.issuer.identity.enums.IdentityStatus;

public record IdentityResponse(UUID clientId, IdentityStatus status) {
}
