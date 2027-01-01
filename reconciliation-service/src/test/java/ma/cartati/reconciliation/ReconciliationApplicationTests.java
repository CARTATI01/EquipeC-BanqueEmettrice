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
    @Autowired ma.cartati.reconciliation.compensation.repository.CompensationFileRepository files;
    @Autowired ma.cartati.reconciliation.reconciliation.service.ReconciliationBatchService batches;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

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
                .andExpect(jsonPath("$.paths['/api/reconciliation/batches'].post.responses['202']").exists())
                .andExpect(jsonPath("$.paths['/api/reconciliation/batches/{id}'].get.responses['200']").exists())
                .andExpect(jsonPath("$.paths['/api/reconciliation/batches/{id}/report'].get.security[0].adminBearer").exists())
                .andExpect(jsonPath("$.paths['/api/reconciliation/batches/{id}/report'].get.responses['200'].content['application/json'].schema['$ref']")
                        .value("#/components/schemas/Report"))
                .andExpect(jsonPath("$.components.schemas.Report.properties.totalDifference.format").value("int64"))
                .andExpect(jsonPath("$.paths['/api/reconciliation/batches/{id}/discrepancies'].get.security[0].adminBearer").exists())
                .andExpect(jsonPath("$.paths['/api/reconciliation/batches/{id}/discrepancies'].get.responses['403']").exists())
                .andExpect(jsonPath("$.paths['/api/reconciliation/discrepancies/{id}/resolution'].post.security[0].adminBearer").exists())
                .andExpect(jsonPath("$.paths['/api/reconciliation/discrepancies/{id}/resolution'].post.responses['409']").exists())
                .andExpect(jsonPath("$.paths['/api/reconciliation/audit/events'].get.operationId")
                        .value("listReconciliationAuditEvents"))
                .andExpect(jsonPath("$.paths['/api/reconciliation/audit/events/{id}'].get.responses['404']").exists())
                .andExpect(jsonPath("$.paths['/api/reconciliation/audit/events'].get.security[0].adminBearer").exists())
                .andExpect(jsonPath("$.components.schemas.ReconciliationAuditPage.properties.hasMore.type").value("boolean"))
                .andExpect(jsonPath("$.components.securitySchemes.switchBearer.scheme").value("bearer"));
    }

    @Test
    void rejectsUnauthenticatedReadsAndDoesNotCreateABatchWithoutAnEngine() throws Exception {
        mvc.perform(get("/api/reconciliation/batches/" + java.util.UUID.randomUUID()))
                .andExpect(status().isUnauthorized());
        var file = files.save(new ma.cartati.reconciliation.compensation.entity.CompensationFile(
                "no-engine", java.time.LocalDate.of(2026, 12, 30), java.util.List.of(), java.time.Instant.now()));
        new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(tx ->
                files.findByFileId(file.getFileId()).orElseThrow().validate());
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                batches.launch(java.util.UUID.randomUUID(), "without-engine-key", file.getFileId()))
                .isInstanceOfSatisfying(ma.cartati.reconciliation.reconciliation.service.BatchRejected.class,
                        failure -> org.assertj.core.api.Assertions.assertThat(failure.code().name())
                                .isEqualTo("RECONCILIATION_ENGINE_UNAVAILABLE"));
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM reconciliation_batches WHERE file_pk = ?", Integer.class, file.getId())).isZero();
    }
}
