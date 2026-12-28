package ma.cartati.issuer.card.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import ma.cartati.issuer.card.dto.IssuedCard;
import ma.cartati.issuer.card.enums.CardOppositionReason;
import ma.cartati.issuer.card.service.CardOppositionService;
import ma.cartati.issuer.common.HttpInputs;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CardOppositionController {
    private final CardOppositionService opposition;

    public CardOppositionController(CardOppositionService opposition) {
        this.opposition = opposition;
    }

    @PostMapping(path = "/api/cards/{id}/block", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "post_api_cards__id__block", tags = "Cartes", summary = "Mettre définitivement une carte en opposition")
    public IssuedCard oppose(@PathVariable("id") String id, @Valid @RequestBody OppositionRequest request,
            @RequestHeader(HttpInputs.IDEMPOTENCY_KEY) String key, HttpServletRequest http) {
        return opposition.oppose(HttpInputs.uuid(id), CardOppositionReason.valueOf(request.reason()),
                HttpInputs.idempotencyKey(http, key));
    }

    public record OppositionRequest(
            @NotNull @Pattern(regexp = "LOST|STOLEN|SUSPECTED_FRAUD|SECURITY_COMPROMISE|CUSTOMER_REQUEST")
            @Schema(implementation = CardOppositionReason.class) String reason) {}
}
