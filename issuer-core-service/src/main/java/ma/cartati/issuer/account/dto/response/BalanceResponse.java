package ma.cartati.issuer.account.dto.response;

import java.util.UUID;

public record BalanceResponse(UUID accountId, long balance, long reservedAmount, long availableBalance, String currency) {
}
