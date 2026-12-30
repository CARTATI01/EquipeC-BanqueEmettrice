package ma.cartati.issuer.payment.dto.response;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.Instant;
import ma.cartati.issuer.payment.entity.PaymentTransaction;
import ma.cartati.issuer.payment.enums.PaymentStatus;

public record TransactionResponse(String transactionId, long amount, String currency, PaymentStatus status,
                                  long refundedAmount, @JsonFormat(shape = JsonFormat.Shape.STRING) Instant createdAt) {
    public static TransactionResponse from(PaymentTransaction payment, BigDecimal refunded) {
        if (refunded.signum() < 0 || refunded.compareTo(payment.getAmount()) > 0) {
            throw new IllegalArgumentException("Invalid refund total");
        }
        return new TransactionResponse(payment.getTransactionId(), payment.getAmount().movePointRight(2).longValueExact(),
                payment.getCurrency(), payment.getStatus(), refunded.movePointRight(2).longValueExact(), payment.getCreatedAt());
    }
}
