package ma.cartati.issuer.security;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.card.controller.CardRevealController;
import ma.cartati.issuer.card.service.CardRevealService;
import ma.cartati.issuer.integration.UserServiceClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = CardRevealController.class, properties = "issuer.card.reveal.enabled=true")
@Import(IssuerSecurityConfiguration.class)
class CardRevealControllerTests {
    private static final UUID CARD = UUID.randomUUID();
    private static final UUID REQUEST = UUID.randomUUID();
    private static final String PATH = "/api/cards/" + CARD + "/sensitive-details/requests";

    @Autowired MockMvc mvc;
    @MockitoBean UserServiceClient users;
    @MockitoBean CardRevealService service;
    @MockitoBean AuditEventWriter audit;

    @Test
    void requiresTlsBearerAndClientRoleBeforeCallingTheService() throws Exception {
        mvc.perform(post(PATH).secure(true)).andExpect(status().isUnauthorized());
        mvc.perform(post(PATH).header("Authorization", "Bearer fictitious"))
                .andExpect(status().isUnauthorized());
        for (String role : new String[]{"ADMIN", "AGENT"}) {
            when(users.currentUser("fictitious")).thenReturn(new UserServiceClient.UserProfile(
                    UUID.randomUUID(), role, "ACTIVE"));
            mvc.perform(post(PATH).secure(true).header("Authorization", "Bearer fictitious"))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }

    @Test
    void returnsOnlyTheContractFieldsWithNoStore() throws Exception {
        when(users.currentUser("fictitious")).thenReturn(new UserServiceClient.UserProfile(
                UUID.randomUUID(), "CLIENT", "ACTIVE"));
        when(service.create(CARD)).thenReturn(new CardRevealService.Ticket(REQUEST, Instant.parse("2030-01-01T00:00:00Z")));
        mvc.perform(post(PATH).secure(true).header("Authorization", "Bearer fictitious"))
                .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.requestId").value(REQUEST.toString()));
        when(service.consume(eq(CARD), eq(REQUEST), eq("fictitious"), any(char[].class)))
                .thenReturn(new CardRevealService.Details("9504000100000008", LocalDate.parse("2030-01-01"), "012"));
        mvc.perform(post(PATH + "/" + REQUEST + "/consume").secure(true)
                        .header("Authorization", "Bearer fictitious")
                        .contentType("application/json").content("{\"password\":\"fictitious\"}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.pan").value("9504000100000008"))
                .andExpect(jsonPath("$.expirationDate").value("2030-01-01"))
                .andExpect(jsonPath("$.cvv").value("012")).andExpect(jsonPath("$.password").doesNotExist());
    }
}
