package ma.cartati.issuer.payment.dto.request;

import com.fasterxml.jackson.databind.JsonNode;

final class PaymentInputs {
    private PaymentInputs() {}

    static String text(JsonNode value) {
        if (value == null || !value.isTextual() || value.textValue().isBlank()
                || value.textValue().codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid payment field");
        }
        return value.textValue();
    }

    static long cents(JsonNode value) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0) {
            throw new IllegalArgumentException("Expected positive integer cents");
        }
        return value.longValue();
    }
}
