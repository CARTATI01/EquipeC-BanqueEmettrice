package ma.cartati.issuer.payment.dto.request;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import ma.cartati.issuer.payment.enums.PaymentChannel;

public record AuthorizationRequest(String transactionId, long amount, String currency, String merchantId,
        PaymentChannel channel, String bin, String last4,
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String encryptedCardData,
        String encryptionKeyId, String cardReference) {

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    static AuthorizationRequest fromJson(JsonNode body) {
        String currency = PaymentInputs.text(body.get("currency"));
        boolean wallet = body.has("cardReference");
        boolean card = body.has("bin") || body.has("last4") || body.has("encryptedCardData") || body.has("encryptionKeyId");
        if (wallet == card || currency.length() != 3) {
            throw new IllegalArgumentException("Invalid authorization");
        }
        String bin = card ? PaymentInputs.text(body.get("bin")) : null;
        String last4 = card ? PaymentInputs.text(body.get("last4")) : null;
        String reference = wallet ? PaymentInputs.text(body.get("cardReference")) : null;
        if (card && (!bin.matches("[0-9]{6,8}") || !last4.matches("[0-9]{4}"))
                || wallet && reference.length() > 128) {
            throw new IllegalArgumentException("Invalid payment instrument");
        }
        PaymentChannel channel = switch (PaymentInputs.text(body.get("channel"))) {
            case "ONLINE" -> PaymentChannel.ONLINE;
            case "TERMINAL" -> PaymentChannel.TERMINAL;
            case "MOBILE_WALLET" -> PaymentChannel.MOBILE_WALLET;
            default -> throw new IllegalArgumentException("Invalid channel");
        };
        if (wallet != (channel == PaymentChannel.MOBILE_WALLET)) {
            throw new IllegalArgumentException("Payment channel and instrument do not match");
        }
        return new AuthorizationRequest(PaymentInputs.text(body.get("transactionId")),
                PaymentInputs.cents(body.get("amount")), currency, PaymentInputs.text(body.get("merchantId")),
                channel, bin, last4, card ? PaymentInputs.text(body.get("encryptedCardData")) : null,
                card ? PaymentInputs.text(body.get("encryptionKeyId")) : null, reference);
    }

    @Override public String toString() { return "AuthorizationRequest[redacted]"; }
}
