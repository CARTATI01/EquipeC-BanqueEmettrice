package ma.cartati.issuer.payment.controller;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.List;
import java.util.Optional;
import ma.cartati.issuer.exception.IssuerExceptionHandler;
import ma.cartati.issuer.idempotency.service.IdempotencyService.IdempotencyConflictException;
import ma.cartati.issuer.payment.controller.PaymentAuthorizationController.SwitchPrincipal;
import ma.cartati.issuer.payment.dto.response.DecisionResponse;
import ma.cartati.issuer.payment.enums.PaymentDecisionReason;
import ma.cartati.issuer.payment.enums.PaymentStatus;
import ma.cartati.issuer.payment.service.PaymentAuthorizationService;
import ma.cartati.issuer.payment.service.PaymentBusinessCalendar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PaymentAuthorizationControllerTests {
    @Test
    void traceFiltersUnsafeValuesWithoutChangingNormalBusinessIds() {
        for (var id : List.of("TXN-2026-000001", "a0110000-0000-4000-8000-000000000001")) {
            org.assertj.core.api.Assertions.assertThat(PaymentAuthorizationController.traceId(id)).isEqualTo(id);
        }
        for (var unsafe : List.of("test\nforged", "0000-0000-0000-0000", "header.payload.signature",
                "000000", "000", "a".repeat(129))) {
            org.assertj.core.api.Assertions.assertThat(PaymentAuthorizationController.traceId(unsafe))
                    .isEqualTo("[redacted]");
        }
    }

    private static final String KEY = "test-request-key-1";
    private static final String BODY = """
            {"transactionId":"payment-1","amount":50000,"currency":"MAD","merchantId":"shop",
             "channel":"TERMINAL","bin":"12345678","last4":"1234","encryptedCardData":"test-envelope",
             "encryptionKeyId":"test-key"}
            """;
    private final PaymentAuthorizationService service = mock(PaymentAuthorizationService.class);
    private final PaymentBusinessCalendar calendar = new PaymentBusinessCalendar("UTC", "00:00");
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new PaymentAuthorizationController(service, Optional.of(calendar)))
            .setControllerAdvice(new IssuerExceptionHandler()).build();

    private MockHttpServletRequestBuilder otpRequest(String value) {
        return post("/api/authorizations/payment-1/otp").contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", KEY).header("X-Correlation-ID", "test-correlation")
                .content("{\"otp\":\"" + value + "\"}")
                .principal(UsernamePasswordAuthenticationToken.authenticated(
                        new SwitchPrincipal("switch-test"), null, List.of()));
    }

    @Test
    void otpDecisionDoesNotExposeCode() throws Exception {
        when(service.confirmOtp(eq("payment-1"), any(), eq("switch-test"), eq(KEY), same(calendar)))
                .thenReturn(new DecisionResponse("payment-1", PaymentStatus.EN_ATTENTE,
                        PaymentDecisionReason.OTP_REQUIRED, null));
        mvc.perform(otpRequest("0".repeat(6))).andExpect(status().isOk())
                .andExpect(jsonPath("$.reason").value("OTP_REQUIRED"))
                .andExpect(jsonPath("$.otp").doesNotExist());
    }

    @Test
    void malformedOtpDoesNotConsumeAttempt() throws Exception {
        mvc.perform(otpRequest("invalid")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.otp").doesNotExist());
        verifyNoInteractions(service);
    }

    private MockHttpServletRequestBuilder request() {
        return post("/api/authorizations").contentType(MediaType.APPLICATION_JSON).content(BODY)
                .principal(UsernamePasswordAuthenticationToken.authenticated(
                        new SwitchPrincipal("switch-test"), null, List.of()));
    }

    private MockHttpServletRequestBuilder valid() {
        return request().header("Idempotency-Key", KEY).header("X-Correlation-ID", "test-correlation");
    }

    @ParameterizedTest
    @CsvSource({
        "AUTORISEE,",
        "ANNULEE,ISSUER_TIMEOUT",
        "ANNULEE,MERCHANT_CANCELLATION",
        "EN_ATTENTE,OTP_REQUIRED",
        "REFUSEE,CARD_BLOCKED",
        "REFUSEE,CARD_EXPIRED",
        "REFUSEE,CARD_ALREADY_USED",
        "REFUSEE,MERCHANT_NOT_ALLOWED",
        "REFUSEE,VIRTUAL_BUDGET_EXCEEDED",
        "REFUSEE,INSUFFICIENT_FUNDS",
        "REFUSEE,LIMIT_EXCEEDED",
        "REFUSEE,INVALID_OTP",
        "REFUSEE,FRAUD_SUSPECTED",
        "REFUSEE,BANK_UNAVAILABLE"
    })
    void businessDecisionsUseHttp200(PaymentStatus status, PaymentDecisionReason reason) throws Exception {
        when(service.authorize(argThat(r -> r.amount() == 50000 && "payment-1".equals(r.transactionId())),
                eq("switch-test"), eq(KEY), same(calendar)))
                .thenReturn(new DecisionResponse("payment-1", status, reason, null));
        var result = mvc.perform(valid()).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.transactionId").value("payment-1"))
                .andExpect(jsonPath("$.status").value(status.name()))
                .andExpect(jsonPath("$.encryptedCardData").doesNotExist());
        if (reason != null) {
            result.andExpect(jsonPath("$.reason").value(reason.name()));
        }
        if (status == PaymentStatus.REFUSEE) {
            result.andExpect(jsonPath("$.authorizationCode").doesNotExist());
        }
    }

    @Test
    void mismatchedChannelAndInstrumentAreRejectedBeforeService() throws Exception {
        String wallet = """
                {"transactionId":"payment-2","amount":50000,"currency":"MAD","merchantId":"shop",
                 "channel":"ONLINE","cardReference":"00000000-0000-4000-8000-000000000001"}
                """;
        for (var body : List.of(wallet, wallet.replace("ONLINE", "TERMINAL"),
                BODY.replace("TERMINAL", "MOBILE_WALLET"))) {
            mvc.perform(valid().content(body)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        verifyNoInteractions(service);
    }

    @Test
    void rejectsMissingDuplicateOrShortHeadersAndFractionalCents() throws Exception {
        for (var call : List.of(request().header("Idempotency-Key", KEY),
                request().header("X-Correlation-ID", "test"),
                request().header("X-Correlation-ID", "test").header("Idempotency-Key", "short"),
                valid().header("Idempotency-Key", "second-request-key"),
                valid().content(BODY.replace("50000", "500.25")))) {
            mvc.perform(call).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                    .andExpect(jsonPath("$.timestamp").exists());
        }
        verifyNoInteractions(service);
    }

    @Test
    void userIdentityCannotActAsSwitch() throws Exception {
        mvc.perform(valid().principal(UsernamePasswordAuthenticationToken.authenticated("client", null, List.of())))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void unknownOrClosedInstrumentReturnsGenericNotFound() throws Exception {
        when(service.authorize(any(), any(), any(), any()))
                .thenThrow(new PaymentAuthorizationService.InstrumentUnavailable());
        mvc.perform(valid()).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.timestamp").exists())
                .andExpect(jsonPath("$.reason").doesNotExist())
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test
    void singleUseConflictIsNotAnIdempotencyFailure() throws Exception {
        when(service.authorize(any(), any(), any(), any()))
                .thenThrow(new PaymentAuthorizationService.SingleUseConflict());
        mvc.perform(valid()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"))
                .andExpect(jsonPath("$.reason").doesNotExist());
    }

    @Test
    void detectsIdempotencyConflict() throws Exception {
        when(service.authorize(any(), any(), any(), any())).thenThrow(new IdempotencyConflictException());
        mvc.perform(valid()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
    }

    @Test
    void missingCalendarDoesNotAllowAuthorization() throws Exception {
        MockMvcBuilders.standaloneSetup(new PaymentAuthorizationController(service, Optional.empty()))
                .build().perform(valid()).andExpect(status().isServiceUnavailable());
        verifyNoInteractions(service);
    }
}
