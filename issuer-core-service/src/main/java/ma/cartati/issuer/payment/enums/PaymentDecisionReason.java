package ma.cartati.issuer.payment.enums;

public enum PaymentDecisionReason {
    OTP_REQUIRED,
    INSUFFICIENT_FUNDS,
    CARD_BLOCKED,
    CARD_EXPIRED,
    LIMIT_EXCEEDED,
    INVALID_OTP,
    FRAUD_SUSPECTED,
    BANK_UNAVAILABLE,
    ISSUER_TIMEOUT,
    MERCHANT_CANCELLATION;

    public boolean isCancellation() {
        return this == ISSUER_TIMEOUT || this == MERCHANT_CANCELLATION;
    }

    public boolean isRefusal() {
        return this != OTP_REQUIRED && !isCancellation();
    }
}
