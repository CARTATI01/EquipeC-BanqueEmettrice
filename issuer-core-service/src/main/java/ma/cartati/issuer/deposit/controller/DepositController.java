package ma.cartati.issuer.deposit.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import ma.cartati.issuer.common.HttpInputs;
import ma.cartati.issuer.deposit.dto.DepositRequest;
import ma.cartati.issuer.deposit.dto.DepositResponse;
import ma.cartati.issuer.deposit.service.DepositService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class DepositController {
    private final DepositService deposits;

    public DepositController(DepositService deposits) {
        this.deposits = deposits;
    }

    @PostMapping(path = "/api/accounts/{id}/deposits", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public DepositResponse post_api_accounts__id__deposits(@PathVariable("id") String id,
            @Valid @RequestBody DepositRequest request, @RequestHeader(HttpInputs.IDEMPOTENCY_KEY) String key,
            HttpServletRequest servletRequest) {
        return DepositResponse.from(deposits.deposit(HttpInputs.uuid(id), request.operationId(), request.amount(),
                request.currency(), HttpInputs.idempotencyKey(servletRequest, key)));
    }
}
