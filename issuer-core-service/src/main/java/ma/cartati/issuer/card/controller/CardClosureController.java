package ma.cartati.issuer.card.controller;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import ma.cartati.issuer.card.dto.ClosureReceipt;
import ma.cartati.issuer.card.service.CardClosureService;
import ma.cartati.issuer.common.HttpInputs;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

@RestController
public class CardClosureController {
    private final CardClosureService closure;

    public CardClosureController(CardClosureService closure) {
        this.closure = closure;
    }

    @PostMapping(path = "/api/cards/{id}/closure", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "post_api_cards__id__closure", tags = "Cartes", summary = "Clôturer définitivement une carte")
    public ClosureReceipt close(@PathVariable("id") String id, @Valid @RequestBody ClosureRequest body,
            @RequestHeader(HttpInputs.IDEMPOTENCY_KEY) String key, HttpServletRequest http) {
        return closure.close(HttpInputs.uuid(id), body.reason(), HttpInputs.idempotencyKey(http, key));
    }

    public record ClosureRequest(@NotBlank String reason) {}
}
