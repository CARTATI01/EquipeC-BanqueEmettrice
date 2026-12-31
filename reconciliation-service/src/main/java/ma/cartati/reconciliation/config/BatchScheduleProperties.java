package ma.cartati.reconciliation.config;

import java.time.ZoneOffset;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.scheduling.support.CronExpression;

/** Configuration for the future automatic batch trigger. */
@ConfigurationProperties("reconciliation.batch.schedule")
public record BatchScheduleProperties(@DefaultValue("false") boolean enabled,
        @DefaultValue("0 5 0 * * *") String cron) {
    public BatchScheduleProperties {
        CronExpression.parse(cron);
        if (enabled) {
            throw new IllegalArgumentException("Automatic reconciliation scheduling is not available yet");
        }
    }

    public ZoneOffset zone() { return ZoneOffset.UTC; }
}
