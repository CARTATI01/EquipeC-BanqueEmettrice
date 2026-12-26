package ma.cartati.issuer.deposit.dto;

import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.deposit.service.DepositService.Result;
import ma.cartati.issuer.ledger.enums.LedgerDirection;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;

public record DepositResponse(String operationId, LedgerEntryType type, LedgerDirection direction, long amount,
                              String currency, Instant createdAt, UUID accountId, UUID fundingSourceId) {
    public static DepositResponse from(Result result) {
        return new DepositResponse(result.operationId(), LedgerEntryType.DEPOSIT, LedgerDirection.CREDIT,
                result.amount(), result.currency(), result.createdAt(), result.accountId(), result.accountId());
    }
}
