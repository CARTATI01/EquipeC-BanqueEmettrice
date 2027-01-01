package ma.cartati.reconciliation.compensation.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Validator;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Collections;
import ma.cartati.reconciliation.compensation.dto.CompensationImportRequest;
import ma.cartati.reconciliation.compensation.dto.FileReceipt;
import ma.cartati.reconciliation.compensation.service.CompensationImportService;
import ma.cartati.reconciliation.compensation.service.CompensationIntegrityService;
import ma.cartati.reconciliation.security.CompensationSecurityConfiguration.Unavailable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@SecurityScheme(name = "switchBearer", type = SecuritySchemeType.HTTP, scheme = "bearer")
public class CompensationImportController {
    private static final String KEY = "Idempotency-Key";
    private static final String CORRELATION = "X-Correlation-ID";
    private final CompensationImportService service;
    private final CompensationIntegrityService integrity;
    private final ObjectMapper json;
    private final Validator validator;
    private final boolean signedHttp;
    private final boolean switchJwt;

    public CompensationImportController(CompensationImportService service, CompensationIntegrityService integrity,
            ObjectMapper json, Validator validator,
            @Value("${reconciliation.compensation.integrity.http-enabled:false}") boolean signedHttp,
            @Value("${reconciliation.switch-jwt.enabled:false}") boolean switchJwt) {
        this.service = service;
        this.integrity = integrity;
        this.json = json;
        this.validator = validator;
        this.signedHttp = signedHttp;
        this.switchJwt = switchJwt;
    }

    @PostMapping(path = "/api/compensation/files", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "post_api_compensation_files", tags = "Compensation",
            summary = "Recevoir un fichier de compensation du Switch",
            description = "Import atomique au statut RECEIVED. En profil signé, SHA-256 et HMAC sont vérifiés avant lecture JSON. "
                    + "Les reprises identiques retournent le reçu initial, même après validation. "
                    + "Un fichier vide est accepté en simulation. Accès fermé sans adaptateur B-C approuvé.",
            security = @SecurityRequirement(name = "switchBearer"),
            parameters = {
                @Parameter(name = KEY, in = ParameterIn.HEADER, required = true,
                        schema = @Schema(type = "string", minLength = 16, maxLength = 128)),
                @Parameter(name = CORRELATION, in = ParameterIn.HEADER, required = true,
                        schema = @Schema(type = "string", minLength = 1)),
                @Parameter(name = "traceparent", in = ParameterIn.HEADER),
                @Parameter(name = "X-Switch-Timestamp", in = ParameterIn.HEADER, description = "Obligatoire en profil signé, ISO-8601 UTC"),
                @Parameter(name = "X-Switch-Checksum", in = ParameterIn.HEADER, description = "Obligatoire en profil signé, SHA-256 Base64"),
                @Parameter(name = "X-Switch-Signature", in = ParameterIn.HEADER, description = "Obligatoire en profil signé, HMAC-SHA256 Base64")
            })
    @ApiResponse(responseCode = "201", description = "Reçu initial du fichier")
    @ApiResponse(responseCode = "400", description = "Requête invalide")
    @ApiResponse(responseCode = "401", description = "Authentification requise ou invalide")
    @ApiResponse(responseCode = "403", description = "Identité non autorisée")
    @ApiResponse(responseCode = "409", description = "Conflit de fichier ou de clé d'idempotence")
    @ApiResponse(responseCode = "503", description = "Import ou authentification indisponible")
    public ResponseEntity<FileReceipt> receive(
            @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @io.swagger.v3.oas.annotations.media.Content(
                            schema = @Schema(implementation = CompensationImportRequest.class)))
            @RequestBody byte[] body, HttpServletRequest http) {
        String key = header(http, KEY, 16, 128);
        String correlation = header(http, CORRELATION, 1, Integer.MAX_VALUE);
        if (switchJwt && !signedHttp) {
            throw new Unavailable();
        }
        if (signedHttp) {
            integrity.verifyHttp(body, header(http, "X-Switch-Timestamp", 1, 64),
                    header(http, "X-Switch-Checksum", 1, 64), header(http, "X-Switch-Signature", 1, 64));
        }
        CompensationImportRequest request;
        try {
            request = json.readerFor(CompensationImportRequest.class)
                    .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(body);
        } catch (IOException failure) {
            throw new IllegalArgumentException("Invalid compensation JSON");
        }
        if (request == null || !validator.validate(request).isEmpty()) {
            throw new IllegalArgumentException("Invalid compensation document");
        }
        return ResponseEntity.status(201).header(CORRELATION, correlation).body(service.receive(key, request));
    }

    private static String header(HttpServletRequest request, String name, int min, int max) {
        var values = Collections.list(request.getHeaders(name));
        if (values.size() != 1) {
            throw new IllegalArgumentException("Expected exactly one header");
        }
        String value = values.getFirst();
        if (value.length() < min || value.length() > max || value.isBlank()
                || value.indexOf(',') >= 0 || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid header");
        }
        return value;
    }
}
