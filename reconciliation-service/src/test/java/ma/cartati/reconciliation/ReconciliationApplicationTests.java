package ma.cartati.reconciliation;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"test", "swagger"})
class ReconciliationApplicationTests {
    @Autowired MockMvc mvc;

    @Test
    void contextLoads() {
    }

    @Test
    void refusesCompensationWithoutAnApprovedAdapter() throws Exception {
        mvc.perform(post("/api/compensation/files").contentType("application/json").content("{}"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
        mvc.perform(post("/api/compensation/files").header("Authorization", "Bearer fictitious")
                        .contentType("application/json").content("{}"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("COMPENSATION_UNAVAILABLE"));
    }

    @Test
    void documentsTheCompensationEndpointWithoutAuthorizingIt() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/compensation/files'].post.responses['201']").exists())
                .andExpect(jsonPath("$.paths['/api/compensation/files'].post.responses['409']").exists())
                .andExpect(jsonPath("$.components.securitySchemes.switchBearer.scheme").value("bearer"));
    }
}
