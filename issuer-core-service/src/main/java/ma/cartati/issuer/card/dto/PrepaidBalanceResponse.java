package ma.cartati.issuer.card.dto;

import java.util.UUID;

public record PrepaidBalanceResponse(UUID cardId, long balance, long reservedAmount, long availableBalance,
                                     String currency) {}
