package ma.cartati.issuer.security;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ma.cartati.issuer.audit.controller.AuditEventController;
import ma.cartati.issuer.audit.enums.*;
import ma.cartati.issuer.audit.repository.AuditEventView;
import ma.cartati.issuer.audit.service.AuditEventReader;
import ma.cartati.issuer.audit.service.AuditEventWriter;
import ma.cartati.issuer.integration.UserServiceClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AuditEventController.class)
@Import(IssuerSecurityConfiguration.class)
class AuditEventControllerTests {
    private static final String PATH = "/api/audit/events";
    private static final UUID ID = UUID.randomUUID();
    @Autowired MockMvc mvc;
    @MockitoBean AuditEventReader reader;
    @MockitoBean AuditEventWriter writer;
    @MockitoBean UserServiceClient users;

    @Test
    void rejectsUnauthenticatedAndNonAdminReads() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        for (String role : List.of("AGENT", "CLIENT")) {
            authenticate(role);
            mvc.perform(get(PATH).header("Authorization", "Bearer fictitious"))
                    .andExpect(status().isForbidden());
            mvc.perform(get(PATH + "/" + ID).header("Authorization", "Bearer fictitious"))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(reader, writer);
    }

    @Test
    void adminReceivesOnlyApprovedFieldsAndCorrectPageMetadata() throws Exception {
        authenticate("ADMIN");
        var view = new AuditEventView(ID, UUID.randomUUID(), AuditActorRole.AGENT, AuditAction.ACCOUNT_VIEW,
                AuditResourceType.BANK_ACCOUNT, UUID.randomUUID(), "unpublished-reference", null,
                Instant.parse("2026-12-20T12:00:00Z"), AuditOutcome.SUCCESS, null);
        when(reader.findPage(any(), eq(0), eq(25))).thenReturn(java.util.Collections.nCopies(26, view));
        when(reader.findById(ID)).thenReturn(Optional.of(view));
        mvc.perform(get(PATH).header("Authorization", "Bearer fictitious"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items.length()").value(25)).andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.items[0].transactionId").doesNotExist());
        mvc.perform(get(PATH + "/" + ID).header("Authorization", "Bearer fictitious"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.event.id").value(ID.toString()))
                .andExpect(jsonPath("$.event.transactionId").doesNotExist());
        mvc.perform(get(PATH + "/" + UUID.randomUUID()).header("Authorization", "Bearer fictitious"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("AUDIT_EVENT_NOT_FOUND"));
        mvc.perform(get(PATH).param("actorId", "invalid").header("Authorization", "Bearer fictitious"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(writer);
    }

    private void authenticate(String role) {
        when(users.currentUser("fictitious")).thenReturn(new UserServiceClient.UserProfile(UUID.randomUUID(), role));
    }
}
