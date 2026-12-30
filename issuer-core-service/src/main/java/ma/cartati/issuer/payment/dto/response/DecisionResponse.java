package ma.cartati.issuer.payment.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import ma.cartati.issuer.payment.entity.PaymentTransaction;
import ma.cartati.issuer.payment.enums.PaymentDecisionReason;
import ma.cartati.issuer.payment.enums.PaymentStatus;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record DecisionResponse(String transactionId, PaymentStatus status, PaymentDecisionReason reason,
                               String authorizationCode) {
    public static DecisionResponse from(PaymentTransaction payment) {
        return new DecisionResponse(payment.getTransactionId(), payment.getStatus(),
                payment.getDecisionReason(), payment.getAuthorizationCode());
    }
}
