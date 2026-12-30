package ma.cartati.issuer.payment.dto.request;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;

public record CaptureRequest(String operationId, long amount, String currency) {
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    static CaptureRequest fromJson(JsonNode body) {
        String currency = PaymentInputs.text(body.get("currency"));
        if (currency.length() != 3) {
            throw new IllegalArgumentException("Invalid currency");
        }
        return new CaptureRequest(PaymentInputs.text(body.get("operationId")),
                PaymentInputs.cents(body.get("amount")), currency);
    }
}
