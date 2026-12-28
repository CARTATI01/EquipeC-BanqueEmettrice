package ma.cartati.issuer.card.controller;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import ma.cartati.issuer.card.service.CardRevealService;
import ma.cartati.issuer.common.HttpInputs;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "issuer.card.reveal.enabled", havingValue = "true")
@RequestMapping(value = "/api/cards/{id}/sensitive-details/requests", produces = MediaType.APPLICATION_JSON_VALUE)
public class CardRevealController {
    private final CardRevealService service;

    public CardRevealController(CardRevealService service) {
        this.service = service;
    }

    @PostMapping
    @Operation(operationId = "createCardRevealRequest", tags = "Cartes",
            description = "CLIENT titulaire. Demande a usage unique valable deux minutes.")
    @ApiResponse(responseCode = "201", description = "Demande creee")
    @ApiResponse(responseCode = "400", description = "INVALID_REQUEST")
    @ApiResponse(responseCode = "401", description = "AUTHENTICATION_REQUIRED")
    @ApiResponse(responseCode = "403", description = "ACCESS_DENIED")
    @ApiResponse(responseCode = "404", description = "Carte inconnue ou hors perimetre")
    @ApiResponse(responseCode = "409", description = "Carte ineligible")
    @ApiResponse(responseCode = "503", description = "Service indisponible")
    public ResponseEntity<CardRevealService.Ticket> create(
            @Parameter(schema = @Schema(format = "uuid")) @PathVariable String id) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(service.create(HttpInputs.uuid(id)));
    }

    @PostMapping(path = "/{requestId}/consume", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "consumeCardRevealRequest", tags = "Cartes",
            description = "CLIENT titulaire. Reauthentification obligatoire. Affichage pendant 30 secondes maximum.")
    @ApiResponse(responseCode = "200", description = "Donnees de carte, jamais mises en cache")
    @ApiResponse(responseCode = "400", description = "INVALID_REQUEST")
    @ApiResponse(responseCode = "401", description = "AUTHENTICATION_REQUIRED")
    @ApiResponse(responseCode = "403", description = "Role ou reauthentification refuse")
    @ApiResponse(responseCode = "404", description = "Carte inconnue ou hors perimetre")
    @ApiResponse(responseCode = "409", description = "Demande inutilisable ou carte ineligible")
    @ApiResponse(responseCode = "406", description = "NOT_ACCEPTABLE")
    @ApiResponse(responseCode = "415", description = "UNSUPPORTED_MEDIA_TYPE")
    @ApiResponse(responseCode = "429", description = "Limite de tentatives atteinte")
    @ApiResponse(responseCode = "503", description = "Service indisponible")
    public ResponseEntity<CardRevealService.Details> consume(
            @Parameter(schema = @Schema(format = "uuid")) @PathVariable String id,
            @Parameter(schema = @Schema(format = "uuid")) @PathVariable String requestId,
            @Valid @RequestBody PasswordRequest body, Authentication authentication) {
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.consume(
                    HttpInputs.uuid(id), HttpInputs.uuid(requestId), (String) authentication.getCredentials(),
                    body.password()));
        } finally {
            java.util.Arrays.fill(body.password(), '\0');
        }
    }

    @Schema(name = "CardRevealPassword")
    public record PasswordRequest(
            @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
            @Schema(type = "string", format = "password", minLength = 1, maxLength = 256)
            @NotNull @Size(min = 1, max = 256) char[] password) {
        @Override
        public String toString() { return "PasswordRequest[redacted]"; }
    }
}
