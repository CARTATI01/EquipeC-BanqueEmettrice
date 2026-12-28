package ma.cartati.issuer.card.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDate;
import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.card.entity.Card;
import ma.cartati.issuer.card.entity.PrepaidCard;
import ma.cartati.issuer.card.entity.VirtualCard;
import ma.cartati.issuer.card.enums.CardStatus;
import ma.cartati.issuer.card.enums.CardType;
import ma.cartati.issuer.card.enums.IdentificationLevel;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record IssuedCard(UUID id, UUID holderId, String maskedPan, CardType type, CardStatus status,
                         LocalDate expirationDate, String currency, UUID accountId, IdentificationLevel identificationLevel,
                         Instant expiresAt, Long maxAmount, Boolean singleUse, String allowedMerchantId) {

    public static IssuedCard from(Card card, UUID accountId) {
        VirtualCard virtual = card instanceof VirtualCard value ? value : null;
        return new IssuedCard(card.getId(), card.getHolderId(), card.getMaskedPan(), card.getType(),
                card.getStatus(), card.getExpirationDate(), card.getPolicy().getCurrency().getCurrencyCode(), accountId,
                card instanceof PrepaidCard prepaid ? prepaid.getIdentificationLevel() : null,
                virtual == null ? null : virtual.getExpiresAt(),
                virtual == null ? null : virtual.getMaxAmount().movePointRight(2).longValueExact(),
                virtual == null ? null : virtual.isSingleUse(),
                virtual == null ? null : virtual.getAllowedMerchantId());
    }
}
