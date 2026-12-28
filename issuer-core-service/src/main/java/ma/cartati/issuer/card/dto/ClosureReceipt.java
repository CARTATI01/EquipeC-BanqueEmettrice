package ma.cartati.issuer.card.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ClosureReceipt(IssuedCard card, long returnedAmount, String currency, String operationId) {
    public static ClosureReceipt withoutRestitution(IssuedCard card) {
        return new ClosureReceipt(card, 0, card.currency(), null);
    }
}
