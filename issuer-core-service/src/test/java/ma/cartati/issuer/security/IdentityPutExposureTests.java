package ma.cartati.issuer.security;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.identity.controller.IdentityVerificationController;
import ma.cartati.issuer.identity.service.IdentityVerificationService;
import ma.cartati.issuer.integration.UserServiceClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(IdentityVerificationController.class)
@Import(IssuerSecurityConfiguration.class)
class IdentityPutExposureTests {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private UserServiceClient users;

    @MockitoBean
    private IdentityVerificationService identities;

    @MockitoBean
    private AuditEventWriter audit;

    @Test
    void deniesIdentityWritesByDefaultEvenForAnAuthenticatedAgent() throws Exception {
        when(users.currentUser("agent")).thenReturn(new UserServiceClient.UserProfile(UUID.randomUUID(), "AGENT"));

        mvc.perform(put("/api/clients/{id}/identity", UUID.randomUUID())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer agent")
                        .header("Idempotency-Key", "identity-exposure-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"VERIFIED\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));

        verifyNoInteractions(identities);
    }
}
