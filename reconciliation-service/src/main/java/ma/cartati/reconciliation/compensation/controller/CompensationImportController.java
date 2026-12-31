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
import jakarta.validation.Valid;
import java.util.Collections;
import ma.cartati.reconciliation.compensation.dto.CompensationImportRequest;
import ma.cartati.reconciliation.compensation.dto.FileReceipt;
import ma.cartati.reconciliation.compensation.service.CompensationImportService;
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

    public CompensationImportController(CompensationImportService service) {
        this.service = service;
    }

    @PostMapping(path = "/api/compensation/files", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "post_api_compensation_files", tags = "Compensation",
            summary = "Recevoir un fichier de compensation du Switch",
            description = "Import atomique. Les reprises identiques retournent le reçu initial, même après validation. "
                    + "Un fichier vide est accepté en simulation. Accès fermé sans adaptateur B-C approuvé.",
            security = @SecurityRequirement(name = "switchBearer"),
            parameters = {
                @Parameter(name = KEY, in = ParameterIn.HEADER, required = true,
                        schema = @Schema(type = "string", minLength = 16, maxLength = 128)),
                @Parameter(name = CORRELATION, in = ParameterIn.HEADER, required = true,
                        schema = @Schema(type = "string", minLength = 1)),
                @Parameter(name = "traceparent", in = ParameterIn.HEADER)
            })
    @ApiResponse(responseCode = "201", description = "Reçu initial du fichier")
    @ApiResponse(responseCode = "400", description = "Requête invalide")
    @ApiResponse(responseCode = "401", description = "Authentification requise ou invalide")
    @ApiResponse(responseCode = "403", description = "Identité non autorisée")
    @ApiResponse(responseCode = "409", description = "Conflit de fichier ou de clé d'idempotence")
    @ApiResponse(responseCode = "503", description = "Import ou authentification indisponible")
    public ResponseEntity<FileReceipt> receive(@Valid @RequestBody CompensationImportRequest request, HttpServletRequest http) {
        String key = header(http, KEY, 16, 128);
        String correlation = header(http, CORRELATION, 1, Integer.MAX_VALUE);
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
