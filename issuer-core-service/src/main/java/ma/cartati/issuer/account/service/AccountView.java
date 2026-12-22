package ma.cartati.issuer.account.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.UUID;
import ma.cartati.issuer.funding.enums.FundingSourceStatus;

public record AccountView(UUID id, UUID clientId, String accountNumber, Currency currency,
                          BigDecimal bookedBalance, BigDecimal reservedAmount, BigDecimal availableBalance,
                          FundingSourceStatus status, Instant createdAt) {
}
