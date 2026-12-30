package ma.cartati.issuer.limit.dto.response;

import java.math.BigDecimal;
import ma.cartati.issuer.card.entity.CardLimitPolicy;

public record LimitUsageResponse(long dailyLimit, long monthlyLimit, long dailyUsed, long monthlyUsed) {
    public static LimitUsageResponse from(CardLimitPolicy policy, BigDecimal daily, BigDecimal monthly) {
        return new LimitUsageResponse(cents(policy.getDailyLimit()), cents(policy.getMonthlyLimit()),
                cents(daily), cents(monthly));
    }

    private static long cents(BigDecimal value) {
        if (value.signum() < 0) {
            throw new IllegalArgumentException("Negative usage");
        }
        return value.movePointRight(2).longValueExact();
    }
}
