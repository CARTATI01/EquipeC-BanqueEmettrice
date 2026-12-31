package ma.cartati.reconciliation;

import ma.cartati.reconciliation.config.BusinessDayProperties;
import ma.cartati.reconciliation.config.BatchScheduleProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties({BusinessDayProperties.class, BatchScheduleProperties.class})
public class ReconciliationApplication {

    public static void main(String[] args) {
        SpringApplication.run(ReconciliationApplication.class, args);
    }
}
