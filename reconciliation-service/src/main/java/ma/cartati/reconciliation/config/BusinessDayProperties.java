package ma.cartati.reconciliation.config;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("reconciliation.business-day")
public record BusinessDayProperties(@DefaultValue("00:00") LocalTime cutoff,
                                    @DefaultValue("0s") Duration gracePeriod) {
    public BusinessDayProperties {
        if (gracePeriod.isNegative()) {
            throw new IllegalArgumentException("Grace period must be non-negative");
        }
    }

    public Instant closesAt(LocalDate businessDate) {
        return businessDate.plusDays(1).atTime(cutoff).toInstant(ZoneOffset.UTC);
    }

    public Instant graceEndsAt(LocalDate businessDate) {
        return closesAt(businessDate).plus(gracePeriod);
    }
}
