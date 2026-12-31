package ma.cartati.issuer.payment.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ma.cartati.issuer.IsolatedH2IntegrationTest;
import java.time.LocalDate;
import java.time.ZoneId;
import ma.cartati.issuer.limit.enums.LimitPeriod;
import ma.cartati.issuer.payment.service.PaymentAuthorizationService.BusinessCalendar;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "eureka.client.enabled=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PaymentAuthorizationSecurityTests extends IsolatedH2IntegrationTest {
    @Autowired private MockMvc mvc;

    @Test
    void configuredPeriodsChangeAtMidnightInCasablanca(@Autowired BusinessCalendar calendar) {
        var zone = ZoneId.of("Africa/Casablanca");
        var first = LocalDate.of(2026, 12, 1);
        var midnight = first.atStartOfDay(zone).toInstant();
        for (var period : LimitPeriod.values()) {
            assertThat(calendar.window(period, midnight.minusNanos(1)).end()).isEqualTo(midnight);
            assertThat(calendar.window(period, midnight).start()).isEqualTo(midnight);
        }
        assertThat(calendar.window(LimitPeriod.DAILY, midnight).end())
                .isEqualTo(first.plusDays(1).atStartOfDay(zone).toInstant());
        assertThat(calendar.window(LimitPeriod.MONTHLY, midnight).end())
                .isEqualTo(first.plusMonths(1).atStartOfDay(zone).toInstant());
    }

    @Test
    void deniesBeforeReadingPayloadUntilSwitchAuthenticationIsConfigured() throws Exception {
        var result = mvc.perform(post("/api/authorizations").contentType("application/json")
                .content("{}")).andReturn();
        assertThat(result.getResponse().getStatus()).isIn(401, 403);
        assertThat(result.getHandler()).isNull();
    }
}
