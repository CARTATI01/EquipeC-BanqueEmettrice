package ma.cartati.issuer.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import ma.cartati.issuer.account.controller.BankAccountController;
import ma.cartati.issuer.account.mapper.BankAccountMapper;
import ma.cartati.issuer.account.service.AccountView;
import ma.cartati.issuer.account.service.BalanceView;
import ma.cartati.issuer.account.service.BankAccountService;
import ma.cartati.issuer.account.service.BankAccountService.OpenedAccount;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.audit.enums.AuditReasonCode;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.funding.enums.FundingSourceStatus;
import ma.cartati.issuer.integration.UserServiceClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(BankAccountController.class)
@Import(IssuerSecurityConfiguration.class)
class BankAccountControllerTests {
    private static final UUID CLIENT = UUID.randomUUID();
    private static final UUID AGENT = UUID.randomUUID();
    private static final UUID ADMIN = UUID.randomUUID();
    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final Currency MAD = Currency.getInstance("MAD");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final String KEY = "account-opening-key";
    private static final String BODY = "{\"clientId\":\"" + CLIENT + "\",\"currency\":\"MAD\"}";
    private static final AccountView VIEW = new AccountView(ACCOUNT, CLIENT, "CPT-000000000001", MAD,
            new BigDecimal("3.25"), new BigDecimal("1.03"), new BigDecimal("2.22"), FundingSourceStatus.BLOCKED, NOW);

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private BankAccountService service;

    @MockitoBean
    private UserServiceClient users;

    @MockitoBean
    private AuditEventWriter audit;

    @BeforeEach
    void delegateAuthentication() {
        when(users.currentUser("agent")).thenReturn(new UserServiceClient.UserProfile(AGENT, "AGENT"));
        when(users.currentUser("client")).thenReturn(new UserServiceClient.UserProfile(CLIENT, "CLIENT"));
        when(users.currentUser("admin")).thenReturn(new UserServiceClient.UserProfile(ADMIN, "ADMIN"));
    }

    @Test
    void agentOpensWithTheHistoricalResponseAndExactFields() throws Exception {
        when(service.openAccount(CLIENT, KEY)).thenReturn(new OpenedAccount(ACCOUNT, CLIENT, VIEW.accountNumber(), NOW));
        mvc.perform(open("agent", BODY).header("Idempotency-Key", KEY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(ACCOUNT.toString()))
                .andExpect(jsonPath("$.clientId").value(CLIENT.toString()))
                .andExpect(jsonPath("$.accountNumber").value(VIEW.accountNumber()))
                .andExpect(jsonPath("$.currency").value("MAD"))
                .andExpect(jsonPath("$.createdAt").value(NOW.toString()))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.balance").value(0))
                .andExpect(jsonPath("$.reservedAmount").value(0))
                .andExpect(jsonPath("$.availableBalance").value(0))
                .andExpect(jsonPath("$.openedBy").doesNotExist());
    }

    @Test
    void listsDetailsAndBalanceForAuthorizedRoles() throws Exception {
        when(service.getMyAccounts()).thenReturn(List.of(VIEW));
        when(service.getClientAccounts(CLIENT)).thenReturn(List.of());
        when(service.getAccount(ACCOUNT)).thenReturn(VIEW);
        when(service.getBalance(ACCOUNT)).thenReturn(new BalanceView(ACCOUNT, VIEW.bookedBalance(),
                VIEW.reservedAmount(), VIEW.availableBalance(), MAD));
        mvc.perform(get("/api/accounts/me").header("Authorization", "Bearer client"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].balance").value(325));
        mvc.perform(get("/api/accounts").param("clientId", CLIENT.toString()).header("Authorization", "Bearer agent"))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        mvc.perform(get("/api/accounts/{id}", ACCOUNT).header("Authorization", "Bearer client"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("BLOCKED"));
        mvc.perform(get("/api/accounts/{id}/balance", ACCOUNT).header("Authorization", "Bearer agent"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accountId").value(ACCOUNT.toString()))
                .andExpect(jsonPath("$.availableBalance").value(222)).andExpect(jsonPath("$.id").doesNotExist());
        verifyNoInteractions(audit);
    }

    @Test
    void auditsOnlyAuthenticatedRoleDenialsBeforeService() throws Exception {
        mvc.perform(get("/api/accounts/{id}", ACCOUNT).header("Authorization", "Bearer admin"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        mvc.perform(open("client", BODY).header("Idempotency-Key", KEY)).andExpect(status().isForbidden());
        mvc.perform(get("/api/accounts/me")).andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"));
        verify(audit).recordConsultation(AuditAction.ACCOUNT_VIEW, ACCOUNT, false);
        verify(audit).recordFailedAttempt(AuditAction.ACCOUNT_OPENING, CLIENT, null, AuditReasonCode.BUSINESS_RULE_REJECTED);
        org.mockito.Mockito.verifyNoMoreInteractions(audit);
        verifyNoInteractions(service);
    }

    @Test
    void validatesStrictUuidMadAndOneBoundedKey() throws Exception {
        mvc.perform(open("agent", BODY)).andExpect(status().isBadRequest());
        mvc.perform(open("agent", BODY).header("Idempotency-Key", KEY, KEY)).andExpect(status().isBadRequest());
        mvc.perform(open("agent", BODY).header("Idempotency-Key", "a".repeat(129))).andExpect(status().isBadRequest());
        mvc.perform(open("agent", BODY.replace("MAD", "EUR")).header("Idempotency-Key", KEY))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/api/accounts/{id}", "1-1-1-1-1").header("Authorization", "Bearer agent"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/accounts").header("Authorization", "Bearer agent")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void preservesNegotiationCodesAndDeniesUnreleasedRoutes() throws Exception {
        mvc.perform(get("/api/accounts/me").header("Authorization", "Bearer client").accept(MediaType.APPLICATION_XML))
                .andExpect(status().isNotAcceptable()).andExpect(jsonPath("$.code").value("NOT_ACCEPTABLE"));
        mvc.perform(open("agent", BODY).header("Idempotency-Key", KEY).contentType(MediaType.TEXT_PLAIN))
                .andExpect(status().isUnsupportedMediaType()).andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
        mvc.perform(post("/api/accounts/{id}/closure", ACCOUNT).header("Authorization", "Bearer agent"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test
    void mapsExistingErrorsAndHidesUnexpectedDetails() throws Exception {
        when(service.getClientAccounts(CLIENT)).thenThrow(new NoSuchElementException("confidential-marker"));
        when(service.getAccount(ACCOUNT)).thenThrow(new IllegalStateException("confidential-marker"));
        mvc.perform(get("/api/accounts").param("clientId", CLIENT.toString()).header("Authorization", "Bearer agent"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("CLIENT_NOT_FOUND"));
        var result = mvc.perform(get("/api/accounts/{id}", ACCOUNT).header("Authorization", "Bearer client"))
                .andExpect(status().isInternalServerError()).andExpect(jsonPath("$.code").value("INTERNAL_ERROR")).andReturn();
        assertThat(result.getResponse().getContentAsString()).doesNotContain("confidential-marker");
        verifyNoInteractions(audit);
    }

    @Test
    void statusRoutesRequireDelegatedAuthenticationAndAuditEachRoleDenialOnce() throws Exception {
        var invalid = mock(UserServiceClient.Failure.class);
        var offline = mock(UserServiceClient.Failure.class);
        when(invalid.status()).thenReturn(HttpStatus.UNAUTHORIZED);
        when(offline.status()).thenReturn(HttpStatus.SERVICE_UNAVAILABLE);
        when(users.currentUser("invalid")).thenThrow(invalid);
        when(users.currentUser("offline")).thenThrow(offline);
        mvc.perform(statusRequest("block", ACCOUNT, "{}").header("X-User-Role", "AGENT"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
        mvc.perform(statusRequest("unblock", ACCOUNT, "{}").header("Authorization", "Bearer invalid"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
        mvc.perform(statusRequest("block", ACCOUNT, "{}").header("Authorization", "Bearer offline"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("USER_SERVICE_UNAVAILABLE"));
        mvc.perform(statusRequest("block", ACCOUNT, "{}").header("Authorization", "Bearer client")
                        .header("X-User-Role", "AGENT").header("X-User-Id", AGENT))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        mvc.perform(statusRequest("unblock", ACCOUNT, "{}").header("Authorization", "Bearer admin"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        verify(audit).recordFailedAttempt(AuditAction.ACCOUNT_BLOCKING, ACCOUNT, null, AuditReasonCode.BUSINESS_RULE_REJECTED);
        verify(audit).recordFailedAttempt(AuditAction.ACCOUNT_UNBLOCKING, ACCOUNT, null, AuditReasonCode.BUSINESS_RULE_REJECTED);
        org.mockito.Mockito.verifyNoMoreInteractions(audit);
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"block", "unblock"})
    void validatesStatusRequestBeforeCallingService(String action) throws Exception {
        String reason = action.equals("block") ? "OPERATIONAL_REVIEW" : "REVIEW_COMPLETED";
        String body = "{\"reason\":\"" + reason + "\"}";
        for (String invalid : List.of("{}", "{\"reason\":null}", "{\"reason\":0}", "{\"reason\":\"0\"}",
                "{\"reason\":\"unknown\"}", "{\"reason\":\" " + reason + "\"}",
                "{\"reason\":\"" + (action.equals("block") ? "REVIEW_COMPLETED" : "OPERATIONAL_REVIEW") + "\"}")) {
            mvc.perform(statusRequest(action, ACCOUNT, invalid).header("Authorization", "Bearer agent")
                            .header("Idempotency-Key", KEY))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        for (var request : List.of(statusRequest(action, ACCOUNT, body),
                statusRequest(action, ACCOUNT, body).header("Idempotency-Key", "short"),
                statusRequest(action, ACCOUNT, body).header("Idempotency-Key", "a".repeat(129)),
                statusRequest(action, ACCOUNT, body).header("Idempotency-Key", KEY, KEY),
                statusRequest(action, "1-1-1-1-1", body).header("Idempotency-Key", KEY))) {
            mvc.perform(request.header("Authorization", "Bearer agent"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mvc.perform(statusRequest(action, ACCOUNT, body).header("Authorization", "Bearer agent")
                        .header("Idempotency-Key", KEY).accept(MediaType.APPLICATION_XML))
                .andExpect(status().isNotAcceptable()).andExpect(jsonPath("$.code").value("NOT_ACCEPTABLE"));
        mvc.perform(statusRequest(action, ACCOUNT, body).header("Authorization", "Bearer agent")
                        .header("Idempotency-Key", KEY).contentType(MediaType.TEXT_PLAIN))
                .andExpect(status().isUnsupportedMediaType()).andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
        verifyNoInteractions(service, audit);
    }

    @Test
    void monetaryMappingNeverRoundsOrOverflowsSilently() {
        var max = BigDecimal.valueOf(Long.MAX_VALUE, 2);
        assertThat(BankAccountMapper.toResponse(new BalanceView(ACCOUNT, max, BigDecimal.ZERO, max, MAD)).balance())
                .isEqualTo(Long.MAX_VALUE);
        for (var invalid : List.of(new BigDecimal("0.001"), max.add(new BigDecimal("0.01")))) {
            assertThatThrownBy(() -> BankAccountMapper.toResponse(
                    new BalanceView(ACCOUNT, invalid, BigDecimal.ZERO, invalid, MAD))).isInstanceOf(ArithmeticException.class);
        }
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder statusRequest(
            String action, Object account, String body) {
        return patch("/api/accounts/{id}/{action}", account, action).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder open(String actor, String body) {
        return post("/api/accounts").header("Authorization", "Bearer " + actor)
                .contentType(MediaType.APPLICATION_JSON).content(body);
    }
}
