package ma.cartati.issuer.identity.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import ma.cartati.issuer.identity.dto.request.IdentityRequest;
import ma.cartati.issuer.identity.dto.response.IdentityResponse;
import ma.cartati.issuer.identity.mapper.IdentityMapper;
import ma.cartati.issuer.identity.service.IdentityVerificationService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/clients/{id}/identity", produces = MediaType.APPLICATION_JSON_VALUE)
public class IdentityVerificationController {

    private static final String UUID_FORMAT = "[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}";

    private final IdentityVerificationService service;

    public IdentityVerificationController(IdentityVerificationService service) {
        this.service = service;
    }

    @GetMapping
    public IdentityResponse consult(@PathVariable("id") @Pattern(regexp = UUID_FORMAT) String id) {
        return IdentityMapper.toResponse(service.consult(UUID.fromString(id)));
    }

    @PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public IdentityResponse decide(
            @PathVariable("id") @Pattern(regexp = UUID_FORMAT) String id,
            @RequestHeader("Idempotency-Key") @Size(min = 16, max = 128) String key,
            @Valid @RequestBody IdentityRequest request,
            HttpServletRequest servletRequest) {
        var keys = servletRequest.getHeaders("Idempotency-Key");
        if (!keys.hasMoreElements() || !key.equals(keys.nextElement()) || keys.hasMoreElements()) {
            throw new IllegalArgumentException("Exactly one Idempotency-Key header is required");
        }
        return IdentityMapper.toResponse(service.decide(UUID.fromString(id), IdentityMapper.toStatus(request), key));
    }
}
