package ma.cartati.issuer.card.controller;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import ma.cartati.issuer.card.dto.ClassicIssue;
import ma.cartati.issuer.card.dto.IssuedCard;
import ma.cartati.issuer.card.dto.PrepaidIssue;
import ma.cartati.issuer.card.dto.VirtualIssue;
import ma.cartati.issuer.card.enums.IdentificationLevel;
import ma.cartati.issuer.card.service.CardIssuanceService;
import ma.cartati.issuer.common.HttpInputs;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/cards", produces = MediaType.APPLICATION_JSON_VALUE)
@ConditionalOnProperty(prefix = "issuer.card.crypto", name = "enabled", havingValue = "true")
public class CardIssuanceController {

    private final CardIssuanceService issuance;

    public CardIssuanceController(CardIssuanceService issuance) {
        this.issuance = issuance;
    }

    @PostMapping(path = "/classic", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "post_api_cards_classic", tags = "Cartes",
            summary = "Émettre une carte classique masquée")
    @ResponseStatus(HttpStatus.CREATED)
    public IssuedCard issueClassic(@Valid @RequestBody ClassicIssue request,
            @RequestHeader(HttpInputs.IDEMPOTENCY_KEY) String key, HttpServletRequest http) {
        return issuance.issueClassic(HttpInputs.uuid(request.accountId()), HttpInputs.idempotencyKey(http, key));
    }

    @PostMapping(path = "/prepaid", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "post_api_cards_prepaid", tags = "Cartes",
            summary = "Émettre une carte prépayée")
    @ResponseStatus(HttpStatus.CREATED)
    public IssuedCard issuePrepaid(@Valid @RequestBody PrepaidIssue request,
            @RequestHeader(HttpInputs.IDEMPOTENCY_KEY) String key, HttpServletRequest http) {
        return issuance.issuePrepaid(HttpInputs.uuid(request.clientId()),
                IdentificationLevel.valueOf(request.identificationLevel()), HttpInputs.idempotencyKey(http, key));
    }

    @PostMapping(path = "/virtual", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "post_api_cards_virtual", tags = "Cartes", summary = "Émettre une carte virtuelle")
    @ResponseStatus(HttpStatus.CREATED)
    public IssuedCard issueVirtual(@Valid @RequestBody VirtualIssue request,
            @RequestHeader(HttpInputs.IDEMPOTENCY_KEY) String key, HttpServletRequest http) {
        return issuance.issueVirtual(HttpInputs.uuid(request.accountId()), request.maxAmount(), request.singleUse(),
                request.expiresAt(), request.allowedMerchantId(), HttpInputs.idempotencyKey(http, key));
    }
}
