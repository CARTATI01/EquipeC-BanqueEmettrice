package ma.cartati.issuer.identity.controller;

import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.util.UUID;
import ma.cartati.issuer.common.HttpInputs;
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

    private final IdentityVerificationService service;

    public IdentityVerificationController(IdentityVerificationService service) {
        this.service = service;
    }

    @GetMapping
    public IdentityResponse consult(@PathVariable("id") @Pattern(regexp = HttpInputs.UUID_FORMAT) String id) {
        return IdentityMapper.toResponse(service.consult(UUID.fromString(id)));
    }

    @Hidden
    @PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public IdentityResponse decide(
            @PathVariable("id") @Pattern(regexp = HttpInputs.UUID_FORMAT) String id,
            @RequestHeader(HttpInputs.IDEMPOTENCY_KEY) String key,
            @Valid @RequestBody IdentityRequest request,
            HttpServletRequest servletRequest) {
        return IdentityMapper.toResponse(service.decide(UUID.fromString(id), IdentityMapper.toStatus(request),
                HttpInputs.idempotencyKey(servletRequest, key)));
    }
}
