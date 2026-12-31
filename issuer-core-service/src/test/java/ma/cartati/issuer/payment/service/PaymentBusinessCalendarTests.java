package ma.cartati.issuer.payment.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import ma.cartati.issuer.limit.enums.LimitPeriod;
import org.junit.jupiter.api.Test;

class PaymentBusinessCalendarTests {
    @Test
    void monthChangesAtConfiguredLocalCutoff() {
        var calendar = new PaymentBusinessCalendar("UTC", "04:00");
        var cutoff = Instant.parse("2028-03-01T04:00:00Z");
        var previous = calendar.window(LimitPeriod.MONTHLY, cutoff.minusNanos(1));
        assertThat(previous.start()).isEqualTo(Instant.parse("2028-02-01T04:00:00Z"));
        assertThat(previous.end()).isEqualTo(cutoff);
        assertThat(calendar.window(LimitPeriod.MONTHLY, cutoff).start()).isEqualTo(cutoff);
        assertThat(calendar.window(LimitPeriod.DAILY, cutoff).start()).isEqualTo(cutoff);
    }

    @Test
    void consecutiveLocalDaysRemainContiguousAcrossClockChanges() {
        var calendar = new PaymentBusinessCalendar("Europe/Paris", "00:00");
        var day = calendar.window(LimitPeriod.DAILY, Instant.parse("2026-03-29T12:00:00Z"));
        assertThat(Duration.between(day.start(), day.end())).isEqualTo(Duration.ofHours(23));
        assertThat(calendar.window(LimitPeriod.DAILY, day.end()).start()).isEqualTo(day.end());
    }
}
