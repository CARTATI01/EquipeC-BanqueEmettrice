package ma.cartati.issuer.security;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.UUID;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.card.controller.CardConsultationController;
import ma.cartati.issuer.card.controller.CardOppositionController;
import ma.cartati.issuer.card.controller.CardClosureController;
import ma.cartati.issuer.card.controller.CardIssuanceController;
import ma.cartati.issuer.card.dto.IssuedCard;
import ma.cartati.issuer.card.dto.PrepaidBalanceResponse;
import ma.cartati.issuer.card.enums.CardStatus;
import ma.cartati.issuer.card.enums.CardType;
import ma.cartati.issuer.card.enums.IdentificationLevel;
import ma.cartati.issuer.card.enums.CardOppositionReason;
import ma.cartati.issuer.card.recharge.RechargeController;
import ma.cartati.issuer.card.recharge.RechargeService;
import ma.cartati.issuer.card.service.CardIssuanceService;
import ma.cartati.issuer.card.service.CardConsultation;
import ma.cartati.issuer.card.service.CardOppositionService;
import ma.cartati.issuer.integration.UserServiceClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = {CardIssuanceController.class, RechargeController.class, CardConsultationController.class,
        CardOppositionController.class, CardClosureController.class},
        properties = "issuer.card.crypto.enabled=true")
@Import(IssuerSecurityConfiguration.class)
class CardIssuanceControllerTests {

    private static final String KEY = "classic-issuance-test";
    private static final UUID ACCOUNT = UUID.randomUUID();

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private CardIssuanceService issuance;

    @MockitoBean
    private RechargeService recharges;

    @MockitoBean
    private CardConsultation consultations;

    @MockitoBean
    private CardOppositionService opposition;

    @MockitoBean
    private ma.cartati.issuer.card.service.CardClosureService closures;

    @MockitoBean
    private AuditEventWriter audit;

    @MockitoBean
    private UserServiceClient users;

    @Test
    void returnsTheContractCardWithOnlyMaskedPan() throws Exception {
        UUID id = UUID.randomUUID();
        UUID holder = UUID.randomUUID();
        authenticate("AGENT");
        when(issuance.issueClassic(ACCOUNT, KEY)).thenReturn(new IssuedCard(id, holder, "************0001",
                CardType.CLASSIC, CardStatus.ACTIVE, LocalDate.of(2031, 12, 31), "MAD", ACCOUNT, null,
                null, null, null, null));
        mvc.perform(request().header("Authorization", "Bearer fake-token").header("Idempotency-Key", KEY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.holderId").value(holder.toString()))
                .andExpect(jsonPath("$.maskedPan").value("************0001"))
                .andExpect(jsonPath("$.type").value("CLASSIC"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.expirationDate").value("2031-12-31"))
                .andExpect(jsonPath("$.currency").value("MAD"))
                .andExpect(jsonPath("$.accountId").value(ACCOUNT.toString()))
                .andExpect(jsonPath("$.pan").doesNotExist())
                .andExpect(jsonPath("$.cvv").doesNotExist())
                .andExpect(jsonPath("$.cardReference").doesNotExist());
    }

    @Test
    void rejectsMissingAuthenticationAndNonAgents() throws Exception {
        mvc.perform(request().header("Idempotency-Key", KEY)).andExpect(status().isUnauthorized());
        for (String role : new String[]{"CLIENT", "ADMIN"}) {
            authenticate(role);
            mvc.perform(request().header("Authorization", "Bearer fake-token").header("Idempotency-Key", KEY))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(issuance);
    }

    @Test
    void rejectsMissingDuplicateOrInvalidInputs() throws Exception {
        authenticate("AGENT");
        mvc.perform(request().header("Authorization", "Bearer fake-token")).andExpect(status().isBadRequest());
        mvc.perform(request().header("Authorization", "Bearer fake-token").header("Idempotency-Key", KEY, KEY))
                .andExpect(status().isBadRequest());
        mvc.perform(request().header("Authorization", "Bearer fake-token").header("Idempotency-Key", "short"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/cards/classic").contentType("application/json").content("{\"accountId\":\"bad\"}")
                .header("Authorization", "Bearer fake-token").header("Idempotency-Key", KEY))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(issuance);
    }

    @Test
    void prepaidReturnsIdentificationLevelAndNoAccountOrSensitiveData() throws Exception {
        authenticate("AGENT");
        when(issuance.issuePrepaid(ACCOUNT, IdentificationLevel.ANONYMOUS, KEY)).thenReturn(
                new IssuedCard(UUID.randomUUID(), ACCOUNT, "************0001", CardType.PREPAID,
                        CardStatus.ACTIVE, LocalDate.of(2031, 12, 31), "MAD", null, IdentificationLevel.ANONYMOUS,
                        null, null, null, null));
        mvc.perform(prepaidRequest("\"ANONYMOUS\"").header("Authorization", "Bearer fake-token")
                        .header("Idempotency-Key", KEY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.identificationLevel").value("ANONYMOUS"))
                .andExpect(jsonPath("$.type").value("PREPAID"))
                .andExpect(jsonPath("$.maskedPan").value("************0001"))
                .andExpect(jsonPath("$.accountId").doesNotExist())
                .andExpect(jsonPath("$.cardReference").doesNotExist())
                .andExpect(jsonPath("$.cvv").doesNotExist());
    }

    @Test
    void prepaidRejectsInvalidInputsAndRoles() throws Exception {
        mvc.perform(prepaidRequest("\"ANONYMOUS\"").header("Idempotency-Key", KEY))
                .andExpect(status().isUnauthorized());
        for (String role : new String[]{"CLIENT", "ADMIN"}) {
            authenticate(role);
            mvc.perform(prepaidRequest("\"ANONYMOUS\"").header("Idempotency-Key", KEY)
                            .header("Authorization", "Bearer fake-token"))
                    .andExpect(status().isForbidden());
        }
        authenticate("AGENT");
        for (String value : new String[]{"null", "0", "\"UNKNOWN\""}) {
            mvc.perform(prepaidRequest(value).header("Idempotency-Key", KEY)
                            .header("Authorization", "Bearer fake-token"))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(prepaidRequest("\"ANONYMOUS\"").header("Idempotency-Key", KEY, KEY)
                        .header("Authorization", "Bearer fake-token"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(issuance);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder prepaidRequest(String level) {
        return post("/api/cards/prepaid").contentType("application/json")
                .content("{\"clientId\":\"" + ACCOUNT + "\",\"identificationLevel\":" + level + "}");
    }

    @Test
    void rechargeReturnsContractOperationAndValidatesMoneyAndRoles() throws Exception {
        authenticate("AGENT");
        UUID source = UUID.randomUUID();
        when(recharges.recharge(ACCOUNT, "cash-op", 50, "MAD", KEY)).thenReturn(new RechargeService.Result(
                "cash-op", 50, "MAD", java.time.Instant.parse("2026-12-20T12:00:00Z"), source));
        mvc.perform(rechargeRequest("50", "MAD").header("Authorization", "Bearer fake-token").header("Idempotency-Key", KEY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.fundingSourceId").value(source.toString()))
                .andExpect(jsonPath("$.operationId").value("cash-op"))
                .andExpect(jsonPath("$.type").value("RECHARGE"))
                .andExpect(jsonPath("$.direction").value("CREDIT"))
                .andExpect(jsonPath("$.amount").value(50))
                .andExpect(jsonPath("$.createdAt").value("2026-12-20T12:00:00Z"))
                .andExpect(jsonPath("$.accountId").doesNotExist())
                .andExpect(jsonPath("$.transactionId").doesNotExist());
        for (String amount : new String[]{"null", "0", "-1", "1.5", "\"50\"", "9223372036854775808"}) {
            mvc.perform(rechargeRequest(amount, "MAD").header("Authorization", "Bearer fake-token")
                    .header("Idempotency-Key", KEY)).andExpect(status().isBadRequest());
        }
        mvc.perform(rechargeRequest("50", "EUR").header("Authorization", "Bearer fake-token")
                .header("Idempotency-Key", KEY)).andExpect(status().isBadRequest());
        for (String role : new String[]{"CLIENT", "ADMIN"}) {
            authenticate(role);
            mvc.perform(rechargeRequest("50", "MAD").header("Authorization", "Bearer fake-token")
                    .header("Idempotency-Key", KEY)).andExpect(status().isForbidden());
        }
        org.mockito.Mockito.verify(recharges).recharge(ACCOUNT, "cash-op", 50, "MAD", KEY);
        org.mockito.Mockito.verifyNoMoreInteractions(recharges);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder rechargeRequest(
            String amount, String currency) {
        return post("/api/cards/{id}/recharges", ACCOUNT).contentType("application/json")
                .content("{\"operationId\":\"cash-op\",\"amount\":" + amount + ",\"currency\":\"" + currency + "\"}");
    }

    @Test
    void virtualRequiresClientAndStrictInputsAndReturnsOnlyMaskedCard() throws Exception {
        var expiry = java.time.Instant.parse("2026-12-20T18:00:00Z");
        UUID holder = UUID.randomUUID();
        when(issuance.issueVirtual(ACCOUNT, 100, true, expiry, null, KEY)).thenReturn(
                new IssuedCard(UUID.randomUUID(), holder, "************0001", CardType.VIRTUAL,
                        CardStatus.ACTIVE, LocalDate.of(2026, 12, 20), "MAD", ACCOUNT, null,
                        expiry, 100L, true, null));
        for (String role : new String[]{"AGENT", "ADMIN"}) {
            authenticate(role);
            mvc.perform(virtualRequest("100", "true").header("Authorization", "Bearer fake-token")
                    .header("Idempotency-Key", KEY)).andExpect(status().isForbidden());
        }
        authenticate("CLIENT");
        for (String amount : new String[]{"0", "-100", "3.2", "\"100\""}) {
            mvc.perform(virtualRequest(amount, "true").header("Authorization", "Bearer fake-token")
                    .header("Idempotency-Key", KEY)).andExpect(status().isBadRequest());
        }
        mvc.perform(virtualRequest("100", "\"true\"").header("Authorization", "Bearer fake-token")
                .header("Idempotency-Key", KEY)).andExpect(status().isBadRequest());
        mvc.perform(virtualRequest("100", "true").header("Authorization", "Bearer fake-token")
                        .header("Idempotency-Key", KEY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.holderId").value(holder.toString()))
                .andExpect(jsonPath("$.maskedPan").value("************0001"))
                .andExpect(jsonPath("$.expiresAt").value(expiry.toString()))
                .andExpect(jsonPath("$.maxAmount").value(100))
                .andExpect(jsonPath("$.singleUse").value(true))
                .andExpect(jsonPath("$.cvv").doesNotExist());
        org.mockito.Mockito.verify(issuance).issueVirtual(ACCOUNT, 100, true, expiry, null, KEY);
        org.mockito.Mockito.verifyNoMoreInteractions(issuance);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder virtualRequest(
            String amount, String singleUse) {
        return post("/api/cards/virtual").contentType("application/json")
                .content("{\"accountId\":\"" + ACCOUNT + "\",\"maxAmount\":" + amount
                        + ",\"singleUse\":" + singleUse + ",\"expiresAt\":\"2026-12-20T18:00:00Z\"}");
    }

    @Test
    void cardReadsEnforceRoleAndExposeOnlyContractFields() throws Exception {
        var card = new IssuedCard(ACCOUNT, UUID.randomUUID(), "************0123", CardType.PREPAID,
                CardStatus.BLOCKED, LocalDate.of(2031, 12, 31), "MAD", null, IdentificationLevel.VERIFIED,
                null, null, null, null);
        when(consultations.myCards()).thenReturn(java.util.List.of(card));
        when(consultations.clientCards(ACCOUNT)).thenReturn(java.util.List.of());
        when(consultations.card(ACCOUNT)).thenReturn(card);
        when(consultations.prepaidBalance(ACCOUNT)).thenReturn(new PrepaidBalanceResponse(ACCOUNT, 800, 230, 570, "MAD"));
        mvc.perform(get("/api/cards/{id}", ACCOUNT)).andExpect(status().isUnauthorized());
        authenticate("ADMIN");
        mvc.perform(get("/api/cards/{id}", ACCOUNT).header("Authorization", "Bearer fake-token"))
                .andExpect(status().isForbidden());
        org.mockito.Mockito.verify(audit).recordConsultation(AuditAction.CARD_VIEW, ACCOUNT, false);
        authenticate("AGENT");
        mvc.perform(get("/api/cards").param("clientId", ACCOUNT.toString()).header("Authorization", "Bearer fake-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        authenticate("CLIENT");
        mvc.perform(get("/api/cards/me").header("Authorization", "Bearer fake-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].maskedPan").value("************0123"))
                .andExpect(jsonPath("$[0].cardReference").doesNotExist())
                .andExpect(jsonPath("$[0].cvv").doesNotExist())
                .andExpect(jsonPath("$[0].pan").doesNotExist())
                .andExpect(jsonPath("$[0].nonce").doesNotExist());
        mvc.perform(get("/api/cards/{id}", ACCOUNT).header("Authorization", "Bearer fake-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("BLOCKED"));
        mvc.perform(get("/api/cards/{id}/prepaid-balance", ACCOUNT).header("Authorization", "Bearer fake-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cardId").value(ACCOUNT.toString()))
                .andExpect(jsonPath("$.balance").value(800))
                .andExpect(jsonPath("$.reservedAmount").value(230))
                .andExpect(jsonPath("$.availableBalance").value(570))
                .andExpect(jsonPath("$.currency").value("MAD"))
                .andExpect(jsonPath("$.fundingSourceId").doesNotExist());
    }

    @Test
    void oppositionAcceptsClientAndAgentWithMandatoryControlledReason() throws Exception {
        when(opposition.oppose(ACCOUNT, CardOppositionReason.LOST, KEY)).thenReturn(
                new IssuedCard(ACCOUNT, UUID.randomUUID(), "************0123", CardType.CLASSIC,
                        CardStatus.BLOCKED, LocalDate.of(2031, 12, 31), "MAD", UUID.randomUUID(), null,
                        null, null, null, null));
        mvc.perform(post("/api/cards/{id}/block", ACCOUNT).contentType("application/json")
                .content("{\"reason\":\"LOST\"}").header("Idempotency-Key", KEY)).andExpect(status().isUnauthorized());
        authenticate("ADMIN");
        mvc.perform(oppositionRequest("{\"reason\":\"LOST\"}")).andExpect(status().isForbidden());
        authenticate("CLIENT");
        for (String invalid : new String[]{"", "{}", "{\"reason\":null}", "{\"reason\":\"INVALID\"}", "{\"reason\":0}"}) {
            mvc.perform(oppositionRequest(invalid)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        for (String role : new String[]{"CLIENT", "AGENT"}) {
            authenticate(role);
            mvc.perform(oppositionRequest("{\"reason\":\"LOST\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("BLOCKED"))
                    .andExpect(jsonPath("$.maskedPan").value("************0123"))
                    .andExpect(jsonPath("$.cvv").doesNotExist())
                    .andExpect(jsonPath("$.cardReference").doesNotExist());
        }
        org.mockito.Mockito.verify(opposition, org.mockito.Mockito.times(2)).oppose(ACCOUNT, CardOppositionReason.LOST, KEY);
        org.mockito.Mockito.verifyNoMoreInteractions(opposition);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder oppositionRequest(String body) {
        return post("/api/cards/{id}/block", ACCOUNT).contentType("application/json").content(body)
                .header("Authorization", "Bearer fake-token").header("Idempotency-Key", KEY);
    }

    @Test
    void closureRequiresAgentAndReasonAndReturnsMaskedReceipt() throws Exception {
        var request = post("/api/cards/{id}/closure", ACCOUNT).contentType("application/json")
                .header("Authorization", "Bearer fake-token").header("Idempotency-Key", KEY);
        for (String role : new String[]{"ADMIN", "CLIENT"}) {
            authenticate(role);
            mvc.perform(request.content("{\"reason\":\"CUSTOMER_REQUEST\"}")).andExpect(status().isForbidden());
        }
        authenticate("AGENT");
        mvc.perform(request.content("{}")).andExpect(status().isBadRequest());
        var card = new IssuedCard(ACCOUNT, UUID.randomUUID(), "************0123", CardType.CLASSIC,
                CardStatus.CLOSED, LocalDate.of(2031, 12, 31), "MAD", ACCOUNT, null, null, null, null, null);
        when(closures.close(ACCOUNT, "CUSTOMER_REQUEST", KEY))
                .thenReturn(ma.cartati.issuer.card.dto.ClosureReceipt.withoutRestitution(card));
        mvc.perform(request.content("{\"reason\":\"CUSTOMER_REQUEST\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.returnedAmount").value(0))
                .andExpect(jsonPath("$.operationId").doesNotExist())
                .andExpect(jsonPath("$.card.status").value("CLOSED"))
                .andExpect(jsonPath("$.card.maskedPan").value("************0123"))
                .andExpect(jsonPath("$.card.cvv").doesNotExist());
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request() {
        return post("/api/cards/classic").contentType("application/json").content("{\"accountId\":\"" + ACCOUNT + "\"}");
    }

    private void authenticate(String role) {
        when(users.currentUser("fake-token")).thenReturn(new UserServiceClient.UserProfile(UUID.randomUUID(), role));
    }
}
