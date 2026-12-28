package ma.cartati.issuer.card.recharge;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.common.HttpInputs;
import ma.cartati.issuer.deposit.dto.DepositRequest;
import ma.cartati.issuer.ledger.enums.LedgerDirection;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

@RestController
public class RechargeController {
    private final RechargeService service;

    RechargeController(RechargeService service) {
        this.service = service;
    }

    @PostMapping(path = "/api/cards/{id}/recharges", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "post_api_cards__id__recharges", tags = "Prépayées",
            summary = "Recharger une carte prépayée")
    public RechargeResponse recharge(@PathVariable("id") String id, @Valid @RequestBody DepositRequest request,
            @RequestHeader(HttpInputs.IDEMPOTENCY_KEY) String key, HttpServletRequest http) {
        var result = service.recharge(HttpInputs.uuid(id), request.operationId(), request.amount(),
                request.currency(), HttpInputs.idempotencyKey(http, key));
        return new RechargeResponse(result.operationId(), LedgerEntryType.RECHARGE, LedgerDirection.CREDIT,
                result.amount(), result.currency(), result.createdAt(), result.fundingSourceId());
    }

    public record RechargeResponse(String operationId, LedgerEntryType type, LedgerDirection direction, long amount,
                                   String currency, Instant createdAt, UUID fundingSourceId) {}
}
