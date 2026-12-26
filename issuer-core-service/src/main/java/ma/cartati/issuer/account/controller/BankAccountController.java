package ma.cartati.issuer.account.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import ma.cartati.issuer.account.dto.request.OpenAccountRequest;
import ma.cartati.issuer.account.dto.request.BlockAccountRequest;
import ma.cartati.issuer.account.dto.request.UnblockAccountRequest;
import ma.cartati.issuer.account.dto.response.AccountResponse;
import ma.cartati.issuer.account.dto.response.AccountStatusChangeResponse;
import ma.cartati.issuer.account.dto.response.BalanceResponse;
import ma.cartati.issuer.account.dto.response.OperationPage;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import ma.cartati.issuer.account.mapper.BankAccountMapper;
import ma.cartati.issuer.account.service.BankAccountService;
import ma.cartati.issuer.common.HttpInputs;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/accounts", produces = MediaType.APPLICATION_JSON_VALUE)
public class BankAccountController {
    private final BankAccountService service;

    public BankAccountController(BankAccountService service) {
        this.service = service;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public AccountResponse post_api_accounts(@Valid @RequestBody OpenAccountRequest request,
            @RequestHeader(HttpInputs.IDEMPOTENCY_KEY) String key, HttpServletRequest servletRequest) {
        return BankAccountMapper.toResponse(service.openAccount(HttpInputs.uuid(request.clientId()),
                HttpInputs.idempotencyKey(servletRequest, key)));
    }

    @GetMapping("/me")
    public List<AccountResponse> get_api_accounts_me() {
        return service.getMyAccounts().stream().map(BankAccountMapper::toResponse).toList();
    }

    @GetMapping
    public List<AccountResponse> get_api_accounts(@RequestParam("clientId") String id) {
        return service.getClientAccounts(HttpInputs.uuid(id)).stream().map(BankAccountMapper::toResponse).toList();
    }

    @GetMapping("/{id}")
    public AccountResponse get_api_accounts__id_(@PathVariable("id") String id) {
        return BankAccountMapper.toResponse(service.getAccount(HttpInputs.uuid(id)));
    }

    @GetMapping("/{id}/balance")
    public BalanceResponse get_api_accounts__id__balance(@PathVariable("id") String id) {
        return BankAccountMapper.toResponse(service.getBalance(HttpInputs.uuid(id)));
    }

    @GetMapping("/{id}/operations")
    public OperationPage get_api_accounts__id__operations(@PathVariable("id") String id,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return BankAccountMapper.toResponse(service.getOperations(HttpInputs.uuid(id), page, size));
    }

    @PatchMapping(path = "/{id}/block", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AccountStatusChangeResponse patch_api_accounts__id__block(@PathVariable("id") String id,
            @Valid @RequestBody BlockAccountRequest request, @RequestHeader(HttpInputs.IDEMPOTENCY_KEY) String key,
            HttpServletRequest servletRequest) {
        return BankAccountMapper.toResponse(service.blockAccount(HttpInputs.uuid(id), request.reason(),
                HttpInputs.idempotencyKey(servletRequest, key)));
    }

    @PatchMapping(path = "/{id}/unblock", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AccountStatusChangeResponse patch_api_accounts__id__unblock(@PathVariable("id") String id,
            @Valid @RequestBody UnblockAccountRequest request, @RequestHeader(HttpInputs.IDEMPOTENCY_KEY) String key,
            HttpServletRequest servletRequest) {
        return BankAccountMapper.toResponse(service.unblockAccount(HttpInputs.uuid(id), request.reason(),
                HttpInputs.idempotencyKey(servletRequest, key)));
    }
}
