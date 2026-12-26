package ma.cartati.issuer.account.mapper;

import java.math.BigDecimal;
import ma.cartati.issuer.account.dto.response.AccountResponse;
import ma.cartati.issuer.account.dto.response.AccountStatusChangeResponse;
import ma.cartati.issuer.account.dto.response.BalanceResponse;
import ma.cartati.issuer.account.dto.response.OperationPage;
import ma.cartati.issuer.ledger.entity.LedgerEntry;
import org.springframework.data.domain.Page;
import ma.cartati.issuer.account.service.AccountView;
import ma.cartati.issuer.account.service.AccountStatusChange;
import ma.cartati.issuer.account.service.BalanceView;
import ma.cartati.issuer.account.service.BankAccountService.OpenedAccount;

public final class BankAccountMapper {
    private BankAccountMapper() {
    }

    public static AccountResponse toResponse(OpenedAccount account) {
        return new AccountResponse(account.id(), account.clientId(), account.accountNumber(),
                account.currency().getCurrencyCode(), cents(account.bookedBalance()), cents(account.reservedAmount()),
                cents(account.availableBalance()), account.status(), account.openedAt());
    }

    public static AccountResponse toResponse(AccountView account) {
        return new AccountResponse(account.id(), account.clientId(), account.accountNumber(),
                account.currency().getCurrencyCode(), cents(account.bookedBalance()), cents(account.reservedAmount()),
                cents(account.availableBalance()), account.status(), account.createdAt());
    }

    public static BalanceResponse toResponse(BalanceView balance) {
        return new BalanceResponse(balance.accountId(), cents(balance.bookedBalance()),
                cents(balance.reservedAmount()), cents(balance.availableBalance()), balance.currency().getCurrencyCode());
    }

    public static AccountStatusChangeResponse toResponse(AccountStatusChange change) {
        return new AccountStatusChangeResponse(change.accountId(), change.status());
    }

    public static OperationPage toResponse(Page<LedgerEntry> entries) {
        var content = entries.stream().map(entry -> new OperationPage.Operation(
                entry.getOperationId(), entry.getType(), entry.getDirection(), cents(entry.getAmount()), entry.getCurrency(),
                entry.getCreatedAt(), entry.getTransactionId(), entry.getFundingSourceId(), entry.getFundingSourceId()))
                .toList();
        return new OperationPage(entries.getNumber(), entries.getSize(), entries.getTotalElements(), content);
    }

    private static long cents(BigDecimal amount) {
        return amount.movePointRight(2).longValueExact();
    }
}
