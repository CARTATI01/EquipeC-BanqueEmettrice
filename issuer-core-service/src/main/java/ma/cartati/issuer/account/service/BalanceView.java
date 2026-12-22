package ma.cartati.issuer.account.service;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.UUID;

public record BalanceView(UUID accountId, BigDecimal bookedBalance, BigDecimal reservedAmount,
                          BigDecimal availableBalance, Currency currency) {
}
