package ma.cartati.issuer.payment.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import ma.cartati.issuer.limit.enums.LimitPeriod;
import ma.cartati.issuer.payment.service.PaymentAuthorizationService.BusinessCalendar;
import ma.cartati.issuer.payment.service.PaymentAuthorizationService.Window;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Calendar days and months are opt-in. Boundaries are calculated in local time, not by adding 24 hours. */
@Component
@ConditionalOnProperty(prefix = "issuer.payment.calendar", name = {"zone", "cutoff"})
public class PaymentBusinessCalendar implements BusinessCalendar {
    private final ZoneId zone;
    private final LocalTime cutoff;

    public PaymentBusinessCalendar(@Value("${issuer.payment.calendar.zone}") String zone,
                                   @Value("${issuer.payment.calendar.cutoff}") String cutoff) {
        this.zone = ZoneId.of(zone);
        this.cutoff = LocalTime.parse(cutoff);
        if (this.cutoff.getNano() % 1000 != 0) {
            throw new IllegalArgumentException("Cutoff must fit PostgreSQL timestamp precision");
        }
    }

    @Override
    public Window window(LimitPeriod period, Instant now) {
        LocalDate day = now.atZone(zone).toLocalDate();
        if (now.isBefore(boundary(day))) {
            day = day.minusDays(1);
        }
        return switch (period) {
            case DAILY -> new Window(boundary(day), boundary(day.plusDays(1)));
            case MONTHLY -> {
                var first = day.withDayOfMonth(1);
                yield new Window(boundary(first), boundary(first.plusMonths(1)));
            }
        };
    }

    private Instant boundary(LocalDate date) {
        return date.atTime(cutoff).atZone(zone).toInstant();
    }
}
