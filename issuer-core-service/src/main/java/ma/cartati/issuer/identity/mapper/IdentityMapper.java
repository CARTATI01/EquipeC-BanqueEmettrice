package ma.cartati.issuer.identity.mapper;

import ma.cartati.issuer.identity.dto.request.IdentityRequest;
import ma.cartati.issuer.identity.dto.response.IdentityResponse;
import ma.cartati.issuer.identity.enums.IdentityStatus;
import ma.cartati.issuer.identity.service.IdentityVerificationService;

public final class IdentityMapper {

    private IdentityMapper() {
    }

    public static IdentityStatus toStatus(IdentityRequest request) {
        return switch (request.status()) {
            case VERIFIED -> IdentityStatus.VERIFIED;
            case REJECTED -> IdentityStatus.REJECTED;
        };
    }

    public static IdentityResponse toResponse(IdentityVerificationService.Result result) {
        return new IdentityResponse(result.clientId(), result.status());
    }
}
