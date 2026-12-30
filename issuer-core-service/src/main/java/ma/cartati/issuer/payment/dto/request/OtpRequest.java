package ma.cartati.issuer.payment.dto.request;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Arrays;

public record OtpRequest(@JsonProperty(access = JsonProperty.Access.WRITE_ONLY) char[] otp)
        implements AutoCloseable {
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    static OtpRequest fromJson(JsonNode body) {
        String value = PaymentInputs.text(body.get("otp"));
        if (!value.matches("[0-9]{6}")) {
            throw new IllegalArgumentException("Invalid confirmation format");
        }
        return new OtpRequest(value.toCharArray());
    }

    @Override public void close() { Arrays.fill(otp, '\0'); }
    @Override public String toString() { return "OtpRequest[redacted]"; }
}
