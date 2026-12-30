package ma.cartati.issuer.payment.dto;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import ma.cartati.issuer.payment.dto.request.*;
import ma.cartati.issuer.payment.dto.response.*;
import ma.cartati.issuer.payment.entity.PaymentTransaction;
import ma.cartati.issuer.payment.enums.*;
import org.junit.jupiter.api.Test;

class PaymentDtoTests {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @Test
    void acceptsExactlyOneInstrumentAndHidesSensitiveInput() throws Exception {
        var body = json.createObjectNode().put("transactionId", "tx").put("amount", 100)
                .put("currency", "MAD").put("merchantId", "shop").put("channel", "ONLINE");
        assertThatThrownBy(() -> json.treeToValue(body, AuthorizationRequest.class)).isInstanceOf(java.io.IOException.class);
        body.put("bin", "123456").put("last4", "1234").put("encryptedCardData", "dummy-envelope")
                .put("encryptionKeyId", "test");
        var request = json.treeToValue(body, AuthorizationRequest.class);
        assertThat(json.writeValueAsString(request)).doesNotContain("dummy-envelope");
        assertThat(request.toString()).doesNotContain("dummy-envelope");
        body.put("cardReference", "test-reference");
        assertThatThrownBy(() -> json.treeToValue(body, AuthorizationRequest.class)).isInstanceOf(java.io.IOException.class);
        var input = json.createObjectNode().put("otp", "0".repeat(6));
        try (var otp = json.treeToValue(input, OtpRequest.class)) {
            assertThat(otp.toString()).doesNotContain("0".repeat(6));
            assertThat(json.writeValueAsString(otp)).doesNotContain("0".repeat(6));
        }
        input.put("otp", 1);
        assertThatThrownBy(() -> json.treeToValue(input, OtpRequest.class)).isInstanceOf(java.io.IOException.class);
    }

    @Test
    void checksCentsAndCancellationReasons() throws Exception {
        var body = json.createObjectNode().put("operationId", "op").put("currency", "MAD").put("amount", 125);
        assertThat(json.treeToValue(body, CaptureRequest.class).amount()).isEqualTo(125);
        body.put("refundId", "refund");
        assertThat(json.treeToValue(body, RefundRequest.class).refundId()).isEqualTo("refund");
        body.put("amount", new BigDecimal("1.5"));
        assertThatThrownBy(() -> json.treeToValue(body, RefundRequest.class)).isInstanceOf(java.io.IOException.class);
        body.put("reason", "CARD_BLOCKED");
        assertThatThrownBy(() -> json.treeToValue(body, ReversalRequest.class)).isInstanceOf(java.io.IOException.class);
        body.put("reason", "ISSUER_TIMEOUT");
        assertThat(json.treeToValue(body, ReversalRequest.class).reason()).isEqualTo(PaymentDecisionReason.ISSUER_TIMEOUT);
    }

    @Test
    void returnsContractFieldsInCents() throws Exception {
        var payment = new PaymentTransaction("tx", new BigDecimal("1.25"), "MAD", PaymentChannel.ONLINE, "shop", Instant.EPOCH);
        payment.requireOtp();
        assertThat(DecisionResponse.from(payment).reason()).isEqualTo(PaymentDecisionReason.OTP_REQUIRED);
        var result = json.valueToTree(TransactionResponse.from(payment, BigDecimal.ZERO));
        assertThat(result.get("amount").asLong()).isEqualTo(125);
        assertThat(result.get("createdAt").asText()).isEqualTo("1970-01-01T00:00:00Z");
        assertThat(result.size()).isEqualTo(6);
    }
}
