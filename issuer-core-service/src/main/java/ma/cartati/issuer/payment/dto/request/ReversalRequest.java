package ma.cartati.issuer.payment.dto.request;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;
import ma.cartati.issuer.payment.enums.PaymentDecisionReason;

public record ReversalRequest(String operationId, PaymentDecisionReason reason) {
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    static ReversalRequest fromJson(JsonNode body) {
        String reason = PaymentInputs.text(body.get("reason"));
        return new ReversalRequest(PaymentInputs.text(body.get("operationId")), switch (reason) {
            case "ISSUER_TIMEOUT" -> PaymentDecisionReason.ISSUER_TIMEOUT;
            case "MERCHANT_CANCELLATION" -> PaymentDecisionReason.MERCHANT_CANCELLATION;
            default -> throw new IllegalArgumentException("Invalid cancellation reason");
        });
    }
}
