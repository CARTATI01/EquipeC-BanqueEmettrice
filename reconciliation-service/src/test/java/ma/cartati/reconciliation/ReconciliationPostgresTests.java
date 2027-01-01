package ma.cartati.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.sql.DriverManager;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import ma.cartati.reconciliation.compensation.dto.CompensationImportRequest;
import ma.cartati.reconciliation.compensation.enums.CompensationFileStatus;
import ma.cartati.reconciliation.compensation.service.CompensationIntegrityDecoder;
import ma.cartati.reconciliation.compensation.service.CompensationIntegrityService;
import ma.cartati.reconciliation.compensation.service.IntegrityFixtures;
import ma.cartati.reconciliation.compensation.service.InvalidCompensationIntegrity;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import ma.cartati.reconciliation.compensation.repository.CompensationImportKeyRepository;
import ma.cartati.reconciliation.security.CompensationSwitchAuthenticator;
import ma.cartati.reconciliation.compensation.entity.CompensationEntry;
import ma.cartati.reconciliation.compensation.entity.CompensationFile;
import ma.cartati.reconciliation.compensation.enums.CompensationEntryType;
import ma.cartati.reconciliation.compensation.repository.CompensationEntryRepository;
import ma.cartati.reconciliation.compensation.repository.CompensationFileRepository;
import ma.cartati.reconciliation.reconciliation.entity.ReconciliationBatch;
import ma.cartati.reconciliation.reconciliation.entity.LedgerSnapshot;
import ma.cartati.reconciliation.reconciliation.entity.ReconciliationResult;
import ma.cartati.reconciliation.reconciliation.repository.ReconciliationResultRepository;
import ma.cartati.reconciliation.discrepancy.entity.Discrepancy;
import ma.cartati.reconciliation.discrepancy.enums.DiscrepancyStatus;
import ma.cartati.reconciliation.discrepancy.enums.DiscrepancyType;
import ma.cartati.reconciliation.discrepancy.repository.DiscrepancyRepository;
import ma.cartati.reconciliation.report.entity.ReconciliationReport;
import ma.cartati.reconciliation.report.repository.ReconciliationReportRepository;
import ma.cartati.reconciliation.reconciliation.enums.ReconciliationBatchStatus;
import ma.cartati.reconciliation.reconciliation.repository.ReconciliationBatchRepository;
import ma.cartati.reconciliation.reconciliation.service.ReconciliationClassification;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "reconciliation.engine.enabled=true")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@EnabledIfSystemProperty(named = "reconciliation.postgres.tests", matches = "true")
class ReconciliationPostgresTests {
    private static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16")
            .withDatabaseName("reconciliation").withReuse(false);
    private static final String APP_PASSWORD = UUID.randomUUID().toString();
    private static final String FLYWAY_PASSWORD = UUID.randomUUID().toString();
    private static final Instant NOW = Instant.parse("2026-12-30T12:00:00Z");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 30);

    @Autowired CompensationFileRepository files;
    @Autowired CompensationEntryRepository entries;
    @Autowired ReconciliationBatchRepository batches;
    @Autowired ReconciliationClassification classification;
    @Autowired ReconciliationResultRepository results;
    @Autowired DiscrepancyRepository discrepancies;
    @Autowired ma.cartati.reconciliation.discrepancy.service.DiscrepancyService discrepancyService;
    @Autowired ReconciliationReportRepository reports;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired MockMvc mvc;
    @Autowired CompensationIntegrityService integrity;
    @Autowired ma.cartati.reconciliation.audit.service.ReconciliationAuditReadService auditReader;
    @MockitoBean CompensationIntegrityDecoder integrityDecoder;
    @MockitoBean CompensationSwitchAuthenticator switchAuthenticator;
    @MockitoSpyBean CompensationImportKeyRepository importKeys;
    @MockitoBean ma.cartati.reconciliation.integration.client.BatchAdminUserService batchAdmins;
    @MockitoBean ma.cartati.reconciliation.integration.client.IssuerLedgerClient issuerLedger;

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry properties) throws Exception {
        properties.add("reconciliation.compensation.integrity.enabled", () -> "true");
        properties.add("reconciliation.compensation.integrity.http-enabled", () -> "true");
        properties.add("CLEARING_HMAC_SECRET", IntegrityFixtures::secret);
        DB.start();
        try (var connection = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
                var statement = connection.createStatement()) {
            statement.execute("CREATE ROLE reconciliation_app LOGIN PASSWORD '" + APP_PASSWORD + "'");
            statement.execute("CREATE ROLE reconciliation_flyway LOGIN PASSWORD '" + FLYWAY_PASSWORD + "'");
            statement.execute("GRANT USAGE, CREATE ON SCHEMA public TO reconciliation_flyway");
            statement.execute("GRANT USAGE ON SCHEMA public TO reconciliation_app");
        }
        properties.add("spring.datasource.url", DB::getJdbcUrl);
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.datasource.username", () -> "reconciliation_app");
        properties.add("spring.datasource.password", () -> APP_PASSWORD);
        properties.add("spring.flyway.url", DB::getJdbcUrl);
        properties.add("spring.flyway.user", () -> "reconciliation_flyway");
        properties.add("spring.flyway.password", () -> FLYWAY_PASSWORD);
        properties.add("spring.flyway.locations", () -> "classpath:db/migration,classpath:db/postgresql");
    }

    @Test
    void auditHttpFiltersAndPaginatesWithStableOrderAndOnlyAllowedFields() throws Exception {
        var actor = UUID.randomUUID();
        var resource = UUID.randomUUID();
        var first = UUID.fromString("00000000-0000-4000-8000-000000000001");
        var second = UUID.fromString("00000000-0000-4000-8000-000000000002");
        for (var id : List.of(first, second)) {
            jdbc.update("""
                    INSERT INTO reconciliation_audit_events
                        (id, actor, actor_id, action, resource_type, resource_id, occurred_at, outcome, reason_code)
                    VALUES (?, 'ADMIN', ?, 'BATCH_LAUNCH_REJECTED', 'COMPENSATION_FILE', ?,
                        TIMESTAMP WITH TIME ZONE '2026-12-30 12:00:00+00', 'REJECTED', 'ACTIVE_BATCH_EXISTS')
                    """, id, actor, resource);
        }
        when(batchAdmins.requireAdmin("fictional-audit-admin")).thenReturn(actor);
        String route = "/api/reconciliation/audit/events";
        String authorization = "Bearer fictional-audit-admin";
        mvc.perform(get(route).header("Authorization", authorization)
                        .param("from", "2026-12-30T12:00:00Z").param("to", "2026-12-31T00:00:00Z")
                        .param("actorId", actor.toString()).param("actorType", "ADMIN")
                        .param("action", "BATCH_LAUNCH_REJECTED").param("resourceType", "COMPENSATION_FILE")
                        .param("resourceId", resource.toString()).param("outcome", "REJECTED").param("limit", "1"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.offset").value(0)).andExpect(jsonPath("$.limit").value(1))
                .andExpect(jsonPath("$.hasMore").value(true)).andExpect(jsonPath("$.items[0].id").value(second.toString()));
        mvc.perform(get(route).header("Authorization", authorization)
                        .param("resourceId", resource.toString()).param("offset", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.offset").value(1))
                .andExpect(jsonPath("$.limit").value(25)).andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.items[0].id").value(first.toString()));
        mvc.perform(get(route).header("Authorization", authorization)
                        .param("resourceId", resource.toString()).param("to", "2026-12-30T12:00:00Z"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        var detail = mvc.perform(get(route + "/" + second).header("Authorization", authorization))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.reasonCode").value("ACTIVE_BATCH_EXISTS"))
                .andExpect(jsonPath("$.occurredAt").value("2026-12-30T12:00:00Z")).andReturn();
        var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(detail.getResponse().getContentAsByteArray());
        assertThat(json.properties()).extracting(Map.Entry::getKey).containsExactlyInAnyOrder(
                "id", "actorType", "actorId", "action", "resourceType", "resourceId", "occurredAt", "outcome", "reasonCode");
        assertThat(json.toString()).doesNotContain(authorization, "fictional-audit-admin");
        mvc.perform(get(route + "/" + UUID.randomUUID()).header("Authorization", authorization))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("AUDIT_EVENT_NOT_FOUND"));
        mvc.perform(get(route + "/invalid").header("Authorization", authorization))
                .andExpect(status().isBadRequest());
        mvc.perform(get(route).header("Authorization", authorization).param("limit", "101"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void auditHttpRefusesUnauthenticatedClientsAndAgentsAndFailsClosed() throws Exception {
        String route = "/api/reconciliation/audit/events";
        mvc.perform(get(route)).andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", "no-store"));
        for (var role : List.of("client", "agent")) {
            when(batchAdmins.requireAdmin("fictional-" + role))
                    .thenThrow(new ma.cartati.reconciliation.security.CompensationSecurityConfiguration.Forbidden());
            mvc.perform(get(route + "/" + UUID.randomUUID()).header("Authorization", "Bearer fictional-" + role))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        }
        when(batchAdmins.requireAdmin("fictional-unavailable"))
                .thenThrow(new ma.cartati.reconciliation.security.CompensationSecurityConfiguration.Unavailable());
        mvc.perform(get(route).header("Authorization", "Bearer fictional-unavailable"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("AUDIT_UNAVAILABLE"));
    }

    @Test
    void auditUsesAppendOnlyPermissionsAndAdminFilters() throws Exception {
        authorizeSwitch();
        String fileId = "audit-body-fixture";
        String key = "audit-fixture-key-01";
        String body = payload(fileId, "[]");
        mvc.perform(importRequest(body, key)).andExpect(status().isCreated());
        mvc.perform(importRequest(body, key)).andExpect(status().isCreated());
        UUID resource = files.findByFileId(fileId).orElseThrow().getId();
        when(batchAdmins.requireAdmin("fictional-admin")).thenReturn(UUID.randomUUID());
        var filter = new ma.cartati.reconciliation.audit.repository.ReconciliationAuditRepository.Filter(
                Instant.EPOCH, Instant.now().plusSeconds(60), null, null, null, null, resource, null);
        var page = auditReader.list("fictional-admin", filter, 0, 1);
        assertThat(page.hasMore()).isFalse();
        assertThat(page.items()).singleElement().satisfies(event -> {
            assertThat(event.action().name()).isEqualTo("FILE_IMPORTED");
            assertThat(event.actor().name()).isEqualTo("SWITCH");
            assertThat(event.toString()).doesNotContain(fileId, key, body);
        });
        for (String operation : List.of("UPDATE reconciliation_audit_events SET reason_code = NULL",
                "DELETE FROM reconciliation_audit_events", "TRUNCATE reconciliation_audit_events")) {
            assertThatThrownBy(() -> jdbc.execute(operation)).isInstanceOf(DataAccessException.class)
                    .hasRootCauseInstanceOf(java.sql.SQLException.class);
        }
    }

    @Test
    void validatesPersistedRowsAndPreservesTheHistoricalImportReceipt() throws Exception {
        authorizeSwitch();
        String id = "integrity-duplicate";
        String key = "integrity-import-01";
        String payload = payload(id, "[%s,%s]".formatted(jsonEntry(7), jsonEntry(7)));
        mvc.perform(importRequest(payload, key)).andExpect(status().isCreated());
        var request = integrityRequest(id, 7, 7);
        when(integrityDecoder.decode(any(byte[].class))).thenReturn(IntegrityFixtures.evidence(request, 2,
                IntegrityFixtures.captures(14)));
        assertThat(integrity.validate(id, new byte[0])).isEqualTo(CompensationFileStatus.VALIDATED);
        assertThat(integrity.validate(id, new byte[0])).isEqualTo(CompensationFileStatus.VALIDATED);
        assertThat(entries.findByFile_FileIdOrderByPositionAsc(id, PageRequest.of(0, 10))).hasSize(2);
        mvc.perform(importRequest(payload, key)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("RECEIVED"));
        var resource = files.findByFileId(id).orElseThrow().getId();
        assertThat(jdbc.queryForList("""
                SELECT action FROM reconciliation_audit_events WHERE resource_id = ? ORDER BY action
                """, String.class, resource)).containsExactly("FILE_IMPORTED", "FILE_VALIDATED");

        String empty = "integrity-empty";
        mvc.perform(importRequest(payload(empty, "[]"), "integrity-empty-01")).andExpect(status().isCreated());
        when(integrityDecoder.decode(any(byte[].class))).thenReturn(
                IntegrityFixtures.evidence(integrityRequest(empty), 0, Map.of()));
        assertThat(integrity.validate(empty, new byte[0])).isEqualTo(CompensationFileStatus.VALIDATED);
    }

    @Test
    void signedImportRejectsInvalidBusinessFieldsAndAcceptsZeroWithoutPromotingTheReceipt() throws Exception {
        authorizeSwitch();
        String id = "business-fields";
        String valid = payload(id, "[" + jsonEntry(0) + "]");
        var invalid = List.of(valid.replace("\"CAPTURE\"", "0"),
                valid.replace("\"CAPTURE\"", "\"CANCEL\""),
                valid.replace("\"amount\":0", "\"amount\":0.5"),
                valid.replace("\"amount\":0", "\"amount\":9223372036854775808"),
                valid.replace(DAY.toString(), "2026-02-30"),
                valid.replace(id, " "));
        for (var body : invalid) {
            assertThat(body).isNotEqualTo(valid);
            mvc.perform(importRequest(body, "business-fields-key"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        assertThat(files.findByFileId(id)).isEmpty();
        mvc.perform(importRequest(valid, "business-fields-key"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("RECEIVED"));
        assertThat(files.findByFileId(id).orElseThrow().getStatus()).isEqualTo(CompensationFileStatus.RECEIVED);
    }

    @Test
    void rejectsBadEvidenceAndRollsBackBeforeConcurrentValidation() throws Exception {
        authorizeSwitch();
        String id = "integrity-concurrent";
        mvc.perform(importRequest(payload(id, "[" + jsonEntry(9) + "]"), "integrity-import-02"))
                .andExpect(status().isCreated());
        var request = integrityRequest(id, 9);
        var valid = IntegrityFixtures.evidence(request, 1, IntegrityFixtures.captures(9));
        var wrongChecksum = valid.checksum().clone();
        wrongChecksum[0] ^= 1;
        var wrongMac = valid.signature().clone();
        wrongMac[0] ^= 1;
        for (var bad : List.of(
                new CompensationIntegrityDecoder.Evidence(request, valid.checksumInput(), wrongChecksum,
                        valid.signatureInput(), valid.signature(), 1, valid.totals()),
                new CompensationIntegrityDecoder.Evidence(request, valid.checksumInput(), valid.checksum(),
                        valid.signatureInput(), wrongMac, 1, valid.totals()),
                IntegrityFixtures.evidence(request, 1, IntegrityFixtures.captures(8)),
                IntegrityFixtures.evidence(request, 2, IntegrityFixtures.captures(9)),
                IntegrityFixtures.evidence(new CompensationImportRequest(id, DAY.minusDays(1), request.entries()),
                        1, IntegrityFixtures.captures(9)),
                IntegrityFixtures.evidence(integrityRequest(id, 10), 1, IntegrityFixtures.captures(10)))) {
            when(integrityDecoder.decode(any(byte[].class))).thenReturn(bad);
            assertThatThrownBy(() -> integrity.validate(id, new byte[0])).isInstanceOf(InvalidCompensationIntegrity.class);
            assertThat(files.findByFileId(id).orElseThrow().getStatus()).isEqualTo(CompensationFileStatus.RECEIVED);
        }
        when(batchAdmins.requireAdmin("fictional-admin")).thenReturn(UUID.randomUUID());
        mvc.perform(batchRequest(id, "integrity-blocked-batch")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("COMPENSATION_FILE_NOT_VALIDATED"));
        when(integrityDecoder.decode(any(byte[].class))).thenReturn(valid);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            assertThat(integrity.validate(id, new byte[0])).isEqualTo(CompensationFileStatus.VALIDATED);
            tx.setRollbackOnly();
        });
        assertThat(files.findByFileId(id).orElseThrow().getStatus()).isEqualTo(CompensationFileStatus.RECEIVED);
        var resource = files.findByFileId(id).orElseThrow().getId();
        assertThat(jdbc.queryForList("""
                SELECT action FROM reconciliation_audit_events WHERE resource_id = ?
                """, String.class, resource)).contains("BATCH_LAUNCH_REJECTED", "FILE_VALIDATION_REJECTED")
                .doesNotContain("FILE_VALIDATED");
        try (var workers = Executors.newFixedThreadPool(2)) {
            var start = new CyclicBarrier(2);
            java.util.concurrent.Callable<CompensationFileStatus> validate = () -> {
                start.await(10, TimeUnit.SECONDS);
                return integrity.validate(id, new byte[0]);
            };
            var first = workers.submit(validate);
            var second = workers.submit(validate);
            assertThat(first.get(20, TimeUnit.SECONDS)).isEqualTo(CompensationFileStatus.VALIDATED);
            assertThat(second.get(20, TimeUnit.SECONDS)).isEqualTo(CompensationFileStatus.VALIDATED);
        }
        assertThat(jdbc.queryForObject("SELECT version FROM compensation_files WHERE file_id = ?", Long.class, id))
                .isEqualTo(1L);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM reconciliation_audit_events WHERE resource_id = ? AND action = 'FILE_VALIDATED'
                """, Long.class, resource)).isEqualTo(1L);
    }

    private static CompensationImportRequest integrityRequest(String id, long... amounts) {
        return new CompensationImportRequest(id, DAY, java.util.Arrays.stream(amounts)
                .mapToObj(amount -> new CompensationImportRequest.Entry("OP-B", "TX-A", amount, "MAD",
                        CompensationEntryType.CAPTURE)).toList());
    }

    @AfterAll
    static void stopDatabase() {
        DB.stop();
    }

    @Test
    void persistsExactAmountsAndDuplicateRowsInTheirOriginalOrder() {
        var repeated = entry(new BigDecimal("92233720368547758.07"));
        var file = files.save(new CompensationFile("duplicates", DAY, List.of(repeated, repeated), NOW));
        var rows = entries.findByFile_FileIdOrderByPositionAsc(file.getFileId(), PageRequest.of(0, 2)).getContent();
        assertThat(rows).extracting(CompensationEntry::getPosition).containsExactly(0, 1);
        assertThat(rows).extracting(CompensationEntry::getAmount).containsExactly(repeated.amount(), repeated.amount());
        assertThat(rows).extracting(CompensationEntry::getTransactionId).containsExactly("TX-A", "TX-A");
        assertThatThrownBy(() -> files.save(new CompensationFile(file.getFileId(), DAY, List.of(repeated), NOW)))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> new CompensationFile("fraction", DAY, List.of(entry(new BigDecimal("0.001"))), NOW))
                .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> new CompensationFile("overflow", DAY,
                List.of(entry(new BigDecimal("92233720368547758.08"))), NOW)).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void retainsEachAttemptAndOnlyUpdatesLifecycleMetadata() {
        var file = files.save(new CompensationFile("history", DAY, List.of(entry(BigDecimal.ZERO)), NOW));
        var tx = new TransactionTemplate(transactions);
        var first = tx.execute(status -> {
            var stored = files.findByFileId(file.getFileId()).orElseThrow();
            stored.validate();
            return batches.save(new ReconciliationBatch(stored, NOW)).getId();
        });
        tx.executeWithoutResult(status -> batches.findById(first).orElseThrow().start(NOW.plusSeconds(1)));
        tx.executeWithoutResult(status -> batches.findById(first).orElseThrow().fail(NOW.plusSeconds(2)));
        var second = tx.execute(status -> batches.save(new ReconciliationBatch(
                files.findByFileId(file.getFileId()).orElseThrow(), NOW.plusSeconds(3))).getId());
        tx.executeWithoutResult(status -> batches.findById(second).orElseThrow().start(NOW.plusSeconds(4)));
        tx.executeWithoutResult(status -> batches.findById(second).orElseThrow().complete(NOW.plusSeconds(5)));
        assertThat(batches.findByFile_FileIdOrderByCreatedAtDescIdDesc(file.getFileId(), PageRequest.of(0, 5)))
                .extracting(ReconciliationBatch::getStatus)
                .containsExactly(ReconciliationBatchStatus.COMPLETED, ReconciliationBatchStatus.FAILED);
        assertThatThrownBy(() -> jdbc.update("UPDATE compensation_files SET business_date = CURRENT_DATE WHERE id = ?", file.getId()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE compensation_entries SET amount_cents = 0 WHERE file_pk = ?", file.getId()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM reconciliation_batches WHERE file_pk = ?", file.getId()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE reconciliation_batches SET status = 'FAILED' WHERE id = ?", second))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void adminLaunchIsAtomicIdempotentAndExclusiveWhileTheEngineRuns() throws Exception {
        UUID admin = UUID.randomUUID();
        when(batchAdmins.requireAdmin("fictional-admin")).thenReturn(admin);
        doThrow(new ma.cartati.reconciliation.security.CompensationSecurityConfiguration.Forbidden())
                .when(batchAdmins).requireAdmin("fictional-client");
        String fileId = "batch-launch";
        var file = files.save(new CompensationFile(fileId, DAY, List.of(), NOW));
        var request = batchRequest(fileId, "batch-primary-key");
        mvc.perform(request).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COMPENSATION_FILE_NOT_VALIDATED"));
        mvc.perform(post("/api/reconciliation/batches").header("Authorization", "Bearer fictional-client")
                .contentType("application/json").content("{\"fileId\":\"batch-launch\"}")).andExpect(status().isForbidden());
        new TransactionTemplate(transactions).executeWithoutResult(tx -> files.findByFileId(fileId).orElseThrow().validate());
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            if (!release.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Fixture timed out");
            }
            return List.of();
        }).when(issuerLedger).read(eq(DAY), anyString(), isNull());
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        UUID batchId;
        try {
            var result = mvc.perform(request).andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.status").value("PENDING")).andReturn();
            batchId = UUID.fromString(mapper.readTree(result.getResponse().getContentAsByteArray()).get("batchId").asText());
            assertThat(entered.await(15, TimeUnit.SECONDS)).isTrue();
            try (var worker = Executors.newSingleThreadExecutor()) {
                var other = worker.submit(() -> mvc.perform(batchRequest(fileId, "batch-secondary-key"))
                        .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ACTIVE_BATCH_EXISTS")));
                other.get(15, TimeUnit.SECONDS);
            }
            mvc.perform(batchRequest(fileId, "batch-primary-key")).andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.batchId").value(batchId.toString()));
            mvc.perform(batchRequest("other-file", "batch-primary-key")).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
            assertThatThrownBy(() -> jdbc.update("""
                    INSERT INTO reconciliation_batches(id,file_pk,created_at,status,version)
                    VALUES(?,?,CURRENT_TIMESTAMP,'PENDING',0)
                    """, UUID.randomUUID(), file.getId())).isInstanceOf(DataAccessException.class);
        } finally {
            release.countDown();
        }
        awaitBatch(batchId, ReconciliationBatchStatus.COMPLETED);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                        "/api/reconciliation/batches/" + batchId).header("Authorization", "Bearer fictional-admin"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
        verify(issuerLedger, times(1)).read(DAY, batchId.toString(), null);
        assertThat(jdbc.queryForList("""
                SELECT action FROM reconciliation_audit_events WHERE resource_id = ? ORDER BY action
                """, String.class, batchId)).containsExactly("BATCH_COMPLETED", "BATCH_LAUNCHED");
    }

    @Test
    void lateReportFailureRollsBackClassificationAndAllowsCleanRetry() {
        var batch = runningBatch(List.of(entry(BigDecimal.ONE)));
        var id = batch.getId();
        var tx = new TransactionTemplate(transactions);
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            classification.classify(id, DAY, List.of(), NOW);
            assertThat(reports.findByBatch_IdAndCurrency(id, "MAD")).isPresent();
            // Force a genuine unique-key violation after all three tables have been flushed.
            reports.saveAndFlush(new ReconciliationReport(batch, "MAD", BigDecimal.ONE, BigDecimal.ZERO,
                    BigDecimal.ZERO, BigDecimal.ZERO, 0, 1, NOW));
        })).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        var page = PageRequest.of(0, 10);
        assertThat(results.findByBatch_IdOrderByIdAsc(id, page)).isEmpty();
        assertThat(discrepancies.findByResult_Batch_IdOrderByIdAsc(id, page)).isEmpty();
        assertThat(reports.findByBatch_IdAndCurrency(id, "MAD")).isEmpty();
        tx.executeWithoutResult(status -> classification.classify(id, DAY, List.of(), NOW));
        assertThat(results.findByBatch_IdOrderByIdAsc(id, page).getContent()).hasSize(1);
        assertThat(discrepancies.findByResult_Batch_IdOrderByIdAsc(id, page).getContent()).hasSize(1);
        assertThat(reports.findByBatch_IdAndCurrency(id, "MAD").orElseThrow().getTotalDifference())
                .isEqualByComparingTo("-1.00");
    }

    @Test
    void signedFileToResolvedDiscrepancyPreservesReportAndReplay() throws Exception {
        authorizeSwitch();
        UUID actor = UUID.randomUUID();
        when(batchAdmins.requireAdmin("fictional-admin")).thenReturn(actor);
        String admin = "Bearer fictional-admin";
        String fileId = "cfl105-day-1";
        String fileKey = "cfl105-import-key";
        String batchKey = "cfl105-batch-key";
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
        var request = new CompensationImportRequest(fileId, DAY, List.of(
                new CompensationImportRequest.Entry("C1", "T1", 10000L, "MAD", CompensationEntryType.CAPTURE),
                new CompensationImportRequest.Entry("R1", "T1", 2500L, "MAD", CompensationEntryType.REFUND),
                new CompensationImportRequest.Entry("R2", "T1", 7500L, "MAD", CompensationEntryType.REFUND)));
        String body = payload(fileId, mapper.writeValueAsString(request.entries()));
        mvc.perform(importRequest(body, fileKey)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("RECEIVED"));
        mvc.perform(batchRequest(fileId, batchKey)).andExpect(status().isConflict());
        verifyNoInteractions(issuerLedger);
        var totals = new CompensationIntegrityDecoder.Totals(java.math.BigInteger.valueOf(10000),
                java.math.BigInteger.valueOf(10000));
        when(integrityDecoder.decode(any(byte[].class))).thenReturn(
                IntegrityFixtures.evidence(request, 3, Map.of("MAD", totals)));
        assertThat(integrity.validate(fileId, new byte[0])).isEqualTo(CompensationFileStatus.VALIDATED);
        when(issuerLedger.read(eq(DAY), anyString(), isNull())).thenReturn(List.of(
                new LedgerSnapshot("S1", "R1", "T1", CompensationEntryType.REFUND, LedgerSnapshot.Direction.CREDIT,
                        LedgerSnapshot.TransactionStatus.CAPTUREE, new BigDecimal("25"), "MAD", NOW),
                new LedgerSnapshot("S1", "C1", "T1", CompensationEntryType.CAPTURE, LedgerSnapshot.Direction.DEBIT,
                        LedgerSnapshot.TransactionStatus.CAPTUREE, new BigDecimal("100"), "MAD", NOW)));
        var launched = mvc.perform(batchRequest(fileId, batchKey)).andExpect(status().isAccepted()).andReturn();
        UUID batch = UUID.fromString(mapper.readTree(launched.getResponse().getContentAsByteArray()).get("batchId").asText());
        awaitBatch(batch, ReconciliationBatchStatus.COMPLETED);
        String path = "/api/reconciliation/batches/" + batch;
        var findings = mvc.perform(get(path + "/discrepancies").header("Authorization", admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].type").value("MISSING_IN_ISSUER"))
                .andExpect(jsonPath("$[0].operationId").value("R2"))
                .andExpect(jsonPath("$[0].expectedAmount").value(7500))
                .andExpect(jsonPath("$[0].actualAmount").doesNotExist())
                .andExpect(jsonPath("$[0].difference").doesNotExist()).andReturn();
        UUID id = UUID.fromString(mapper.readTree(findings.getResponse().getContentAsByteArray()).get(0).get("id").asText());
        var report = mvc.perform(get(path + "/report").header("Authorization", admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.matchedCount").value(2))
                .andExpect(jsonPath("$.discrepancyCount").value(1))
                .andExpect(jsonPath("$.totalExpected").value(0))
                .andExpect(jsonPath("$.totalActual").value(7500))
                .andExpect(jsonPath("$.totalDifference").value(7500))
                .andReturn().getResponse().getContentAsString();
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(resolution(id, "cfl105-resolution-key", "External correction checked")
                            .header("Authorization", admin))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RESOLVED"));
        }
        mvc.perform(importRequest(body, fileKey)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("RECEIVED"));
        mvc.perform(batchRequest(fileId, batchKey)).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.batchId").value(batch.toString()))
                .andExpect(jsonPath("$.status").value("COMPLETED"));
        mvc.perform(get(path + "/discrepancies").header("Authorization", admin))
                .andExpect(jsonPath("$[0].status").value("RESOLVED"));
        mvc.perform(get(path + "/report").header("Authorization", admin))
                .andExpect(status().isOk()).andExpect(content().string(report));
        verify(issuerLedger, times(1)).read(DAY, batch.toString(), null);
        assertThat(jdbc.queryForObject("SELECT count(discrepancy_id) FROM discrepancy_resolutions WHERE discrepancy_id=?",
                Integer.class, id)).isOne();
    }

    @Test
    void manualBatchPublishesAllObservationsBeforeCompletionAndReplaysWithoutReadingAgain() throws Exception {
        when(batchAdmins.requireAdmin("fictional-admin")).thenReturn(UUID.randomUUID());
        String fileId = "batch-real-classification";
        files.save(new CompensationFile(fileId, DAY, List.of(entry(BigDecimal.TEN),
                new CompensationEntry.Input("R1", "TX-A", BigDecimal.ONE, "MAD", CompensationEntryType.REFUND)), NOW));
        new TransactionTemplate(transactions).executeWithoutResult(tx -> files.findByFileId(fileId).orElseThrow().validate());
        when(issuerLedger.read(eq(DAY), anyString(), isNull())).thenAnswer(call -> {
            if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
                throw new IllegalStateException("Remote call inside transaction");
            }
            return List.of(new LedgerSnapshot("S1", "OP-B", "TX-A", CompensationEntryType.CAPTURE,
                    LedgerSnapshot.Direction.DEBIT, LedgerSnapshot.TransactionStatus.CAPTUREE, BigDecimal.TEN, "MAD", NOW));
        });
        String key = "batch-real-execution-key";
        var response = mvc.perform(batchRequest(fileId, key)).andExpect(status().isAccepted()).andReturn();
        UUID id = UUID.fromString(new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(response.getResponse().getContentAsByteArray()).get("batchId").asText());
        awaitBatch(id, ReconciliationBatchStatus.COMPLETED);
        mvc.perform(batchRequest(fileId, key)).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.batchId").value(id.toString()))
                .andExpect(jsonPath("$.status").value("COMPLETED"));
        verify(issuerLedger, times(1)).read(DAY, id.toString(), null);
        var page = PageRequest.of(0, 10);
        assertThat(results.findByBatch_IdOrderByIdAsc(id, page).getContent()).hasSize(2);
        assertThat(discrepancies.findByResult_Batch_IdOrderByIdAsc(id, page).getContent())
                .extracting(Discrepancy::getType).containsExactly(DiscrepancyType.MISSING_IN_ISSUER);
        var report = reports.findByBatch_IdAndCurrency(id, "MAD").orElseThrow();
        assertThat(report.getMatchedCount()).isOne();
        assertThat(report.getDiscrepancyCount()).isOne();
        assertThat(report.getTotalDifference()).isEqualByComparingTo("1.00");
    }

    @Test
    void engineFailureLeavesAnExplicitFailedExecution() throws Exception {
        when(batchAdmins.requireAdmin("fictional-admin")).thenReturn(UUID.randomUUID());
        String fileId = "batch-failure";
        files.save(new CompensationFile(fileId, DAY, List.of(entry(BigDecimal.ONE)), NOW));
        new TransactionTemplate(transactions).executeWithoutResult(tx -> files.findByFileId(fileId).orElseThrow().validate());
        doThrow(new IllegalStateException("fictional ledger failure")).when(issuerLedger).read(eq(DAY), anyString(), isNull());
        var result = mvc.perform(batchRequest(fileId, "batch-failure-key")).andExpect(status().isAccepted()).andReturn();
        var id = new com.fasterxml.jackson.databind.ObjectMapper().readTree(result.getResponse().getContentAsByteArray())
                .get("batchId").asText();
        awaitBatch(UUID.fromString(id), ReconciliationBatchStatus.FAILED);
        assertThat(results.findByBatch_IdOrderByIdAsc(UUID.fromString(id), PageRequest.of(0, 1))).isEmpty();
        assertThat(discrepancies.findByResult_Batch_IdOrderByIdAsc(UUID.fromString(id), PageRequest.of(0, 1))).isEmpty();
        assertThat(reports.findByBatch_IdAndCurrency(UUID.fromString(id), "MAD")).isEmpty();
        assertThat(jdbc.queryForObject("""
                SELECT reason_code FROM reconciliation_audit_events
                WHERE resource_id = ? AND action = 'BATCH_FAILED' AND outcome = 'FAILURE'
                """, String.class, UUID.fromString(id))).isEqualTo("ENGINE_FAILURE");
    }

    private void awaitBatch(UUID id, ReconciliationBatchStatus expected) throws InterruptedException {
        for (int retry = 0; retry < 150; retry++) {
            if (batches.findById(id).orElseThrow().getStatus() == expected) {
                return;
            }
            Thread.sleep(100);
        }
        assertThat(batches.findById(id).orElseThrow().getStatus()).isEqualTo(expected);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder batchRequest(String fileId, String key) {
        return post("/api/reconciliation/batches").header("Authorization", "Bearer fictional-admin")
                .header("Idempotency-Key", key).contentType("application/json")
                .content("{\"fileId\":\"" + fileId + "\"}");
    }

    @Test
    void refusesIncompleteImportsAndAdditionalRowsWithTheApplicationRole() {
        assertThat(jdbc.queryForObject("SELECT current_user", String.class)).isEqualTo("reconciliation_app");
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> jdbc.update("""
                INSERT INTO compensation_files
                  (id,file_id,business_date,received_at,entry_count,status,version)
                VALUES (?, 'incomplete', CURRENT_DATE, CURRENT_TIMESTAMP, 1, 'RECEIVED', 0)
                """, UUID.randomUUID()))).isInstanceOf(RuntimeException.class);
        assertThat(files.findByFileId("incomplete")).isEmpty();
        var file = files.save(new CompensationFile("sealed", DAY, List.of(entry(BigDecimal.ONE)), NOW));
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO compensation_entries
                  (id,file_pk,position,operation_id,transaction_id,amount_cents,currency,type)
                VALUES (?, ?, 1, 'OP', 'TX', 1, 'MAD', 'CAPTURE')
                """, UUID.randomUUID(), file.getId())).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM compensation_entries WHERE file_pk = ?", file.getId()))
                .isInstanceOf(DataAccessException.class);
    }

    private ReconciliationBatch runningBatch() {
        return runningBatch(List.of(entry(BigDecimal.ONE), entry(BigDecimal.ONE)));
    }

    private ReconciliationBatch runningBatch(List<CompensationEntry.Input> lines) {
        var file = files.save(new CompensationFile(UUID.randomUUID().toString(), DAY, lines, NOW));
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> files.findByFileId(file.getFileId()).orElseThrow().validate());
        var batch = batches.save(new ReconciliationBatch(file, NOW));
        tx.executeWithoutResult(status -> batches.findById(batch.getId()).orElseThrow().start(NOW));
        return batch;
    }

    @Test
    void resultsPreserveOccurrencesAndEnforceUniquenessPerBatch() {
        var batch = runningBatch();
        var rows = batch.getFile().getEntries();
        var capture = new LedgerSnapshot("S1", "OP-B", "TX-A", CompensationEntryType.CAPTURE,
                LedgerSnapshot.Direction.DEBIT, LedgerSnapshot.TransactionStatus.REMBOURSEE, BigDecimal.ONE, "MAD", NOW);
        var refund = new LedgerSnapshot("S1", "RF1", "TX-A", CompensationEntryType.REFUND,
                LedgerSnapshot.Direction.CREDIT, LedgerSnapshot.TransactionStatus.REMBOURSEE, BigDecimal.ONE, "MAD", NOW);
        var pair = results.saveAndFlush(new ReconciliationResult(batch, rows.getFirst(), capture, true, NOW));
        var onlyB = results.saveAndFlush(new ReconciliationResult(batch, rows.getLast(), null, false, NOW));
        var onlyC = results.saveAndFlush(new ReconciliationResult(batch, null, refund, false, NOW));
        discrepancies.saveAndFlush(new Discrepancy(onlyB, DiscrepancyType.DUPLICATE, NOW));
        discrepancies.saveAndFlush(new Discrepancy(onlyC, DiscrepancyType.MISSING_IN_CLEARING, NOW));
        assertThat(results.findByBatch_IdOrderByIdAsc(batch.getId(), PageRequest.of(0, 10)).getContent()).hasSize(3);
        assertThat(results.findById(pair.getId()).orElseThrow().getLedger().getAmount()).isEqualByComparingTo("1.00");
        assertThat(results.findById(onlyB.getId()).orElseThrow().getLedger()).isNull();
        assertThat(results.findById(onlyC.getId()).orElseThrow().getEntry()).isNull();
        assertThat(discrepancies.findByResult_Batch_IdOrderByIdAsc(batch.getId(), PageRequest.of(0, 10)).getContent())
                .hasSize(2).extracting(Discrepancy::getStatus).containsOnly(DiscrepancyStatus.DETECTED);
        assertThatThrownBy(() -> results.saveAndFlush(new ReconciliationResult(batch, rows.getFirst(), null, false, NOW)))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> results.saveAndFlush(new ReconciliationResult(batch, null, refund, false, NOW)))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> discrepancies.saveAndFlush(new Discrepancy(onlyB, DiscrepancyType.DUPLICATE, NOW)))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO reconciliation_discrepancies(id,result_id,type,status,detected_at)
                VALUES (?,?,'DUPLICATE','DETECTED',CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), pair.getId())).isInstanceOf(DataAccessException.class);
    }

    @Test
    void databaseRejectsCrossFileLinksAndFalseMatches() {
        var batch = runningBatch();
        var file = batch.getFile();
        var other = runningBatch().getFile();
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO reconciliation_results(id,batch_id,file_pk,entry_id,matched,recorded_at)
                VALUES (?,?,?,?,FALSE,CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), batch.getId(), file.getId(), other.getEntries().getFirst().getId()))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO reconciliation_results(id,batch_id,file_pk,entry_id,matched,recorded_at,
                    funding_source_id,operation_id,transaction_id,entry_type,direction,transaction_status,
                    amount_cents,currency,ledger_created_at)
                VALUES (?,?,?,?,TRUE,CURRENT_TIMESTAMP,'S1','OP-B','TX-A','CAPTURE','DEBIT','CAPTUREE',
                        101,'MAD',CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), batch.getId(), file.getId(), file.getEntries().getFirst().getId()))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void reportKeepsExactLargeTotalsAndRollsBackWithResults() {
        var batch = runningBatch();
        var large = new BigDecimal("92233720368547758.08");
        var row = batch.getFile().getEntries().getFirst();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            var result = results.saveAndFlush(new ReconciliationResult(batch, row, null, false, NOW));
            discrepancies.saveAndFlush(new Discrepancy(result, DiscrepancyType.MISSING_IN_ISSUER, NOW));
            reports.saveAndFlush(new ReconciliationReport(batch, "MAD", large, BigDecimal.ZERO,
                    BigDecimal.ZERO, BigDecimal.ZERO, 0, 1, NOW));
            tx.setRollbackOnly();
        });
        assertThat(results.findByBatch_IdOrderByIdAsc(batch.getId(), PageRequest.of(0, 10))).isEmpty();
        assertThat(reports.findByBatch_IdAndCurrency(batch.getId(), "MAD")).isEmpty();
        for (String currency : List.of("MAD", "EUR")) {
            reports.saveAndFlush(new ReconciliationReport(batch, currency, large, BigDecimal.ZERO,
                    BigDecimal.ZERO, BigDecimal.ONE, 0, 1, NOW));
        }
        var stored = reports.findByBatch_IdAndCurrency(batch.getId(), "MAD").orElseThrow();
        assertThat(stored.getCapturedExpected()).isEqualByComparingTo(large);
        assertThat(stored.getTotalDifference()).isEqualByComparingTo("-92233720368547759.08");
        assertThatThrownBy(() -> reports.saveAndFlush(new ReconciliationReport(batch, "MAD", large,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ONE, 0, 1, NOW))).isInstanceOf(DataAccessException.class);
        for (String table : List.of("reconciliation_results", "reconciliation_discrepancies", "reconciliation_reports")) {
            assertThat(jdbc.queryForObject("SELECT has_table_privilege(current_user, ?, 'UPDATE, DELETE, TRUNCATE')",
                    Boolean.class, table)).isFalse();
        }
    }

    @Test
    void classificationCommitsOrRollsBackAllObservationsWithCaller() {
        var batch = runningBatch(List.of(entry(BigDecimal.ONE),
                new CompensationEntry.Input("other", "TX-B", BigDecimal.TEN, "MAD", CompensationEntryType.CAPTURE)));
        var ledger = List.of(new LedgerSnapshot("S1", "OP-B", "TX-A", CompensationEntryType.CAPTURE,
                LedgerSnapshot.Direction.DEBIT, LedgerSnapshot.TransactionStatus.CAPTUREE, BigDecimal.ONE, "MAD", NOW));
        var page = PageRequest.of(0, 10);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> {
            classification.classify(batch.getId(), DAY, ledger, NOW);
            assertThat(discrepancies.findByResult_Batch_IdOrderByIdAsc(batch.getId(), page).getContent()).hasSize(1);
            status.setRollbackOnly();
        });
        assertThat(results.findByBatch_IdOrderByIdAsc(batch.getId(), page).getContent()).isEmpty();
        tx.executeWithoutResult(status -> classification.classify(batch.getId(), DAY, ledger, NOW));
        assertThat(results.findByBatch_IdOrderByIdAsc(batch.getId(), page).getContent())
                .extracting(ReconciliationResult::isMatched).containsExactlyInAnyOrder(true, false);
        assertThat(discrepancies.findByResult_Batch_IdOrderByIdAsc(batch.getId(), page).getContent())
                .extracting(Discrepancy::getType).containsExactly(DiscrepancyType.MISSING_IN_ISSUER);
    }

    @Test
    void discrepanciesAreAdminOnlyAndDistinguishMissingFromEmpty() throws Exception {
        var batch = runningBatch(List.of(entry(new BigDecimal("11.23"))));
        String path = "/api/reconciliation/batches/{id}/discrepancies";
        String admin = "Bearer fictional-admin";
        when(batchAdmins.requireAdmin("fictional-admin")).thenReturn(UUID.randomUUID());
        when(batchAdmins.requireAdmin("fictional-agent"))
                .thenThrow(new ma.cartati.reconciliation.security.CompensationSecurityConfiguration.Forbidden());
        mvc.perform(get(path, batch.getId())).andExpect(status().isUnauthorized());
        mvc.perform(get(path, batch.getId()).header("Authorization", "Bearer fictional-agent"))
                .andExpect(status().isForbidden());
        mvc.perform(get(path, UUID.randomUUID()).header("Authorization", admin)).andExpect(status().isNotFound());
        mvc.perform(get(path, batch.getId()).header("Authorization", admin))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
        var actual = new LedgerSnapshot("S1", "OP-B", "TX-A", CompensationEntryType.CAPTURE,
                LedgerSnapshot.Direction.DEBIT, LedgerSnapshot.TransactionStatus.CAPTUREE, BigDecimal.TEN, "MAD", NOW);
        new TransactionTemplate(transactions).executeWithoutResult(tx ->
                classification.classify(batch.getId(), DAY, List.of(actual), NOW));
        mvc.perform(get(path, batch.getId()).header("Authorization", admin))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$[0].operationId").value("OP-B"))
                .andExpect(jsonPath("$[0].type").value("AMOUNT_MISMATCH"))
                .andExpect(jsonPath("$[0].expectedAmount").value(1123))
                .andExpect(jsonPath("$[0].actualAmount").value(1000))
                .andExpect(jsonPath("$[0].difference").value(-123))
                .andExpect(jsonPath("$[0].status").value("DETECTED"))
                .andExpect(jsonPath("$[0].fundingSourceId").doesNotExist());
    }

    @Test
    void reportIsAdminOnlyAndPublishedAtomicallyWithClassification() throws Exception {
        var batch = runningBatch(List.of(entry(new BigDecimal("11.23")), entry(new BigDecimal("11.23"))));
        var id = batch.getId();
        String path = "/api/reconciliation/batches/{id}/report";
        String admin = "Bearer fictional-admin";
        when(batchAdmins.requireAdmin("fictional-admin")).thenReturn(UUID.randomUUID());
        when(batchAdmins.requireAdmin("fictional-agent"))
                .thenThrow(new ma.cartati.reconciliation.security.CompensationSecurityConfiguration.Forbidden());
        mvc.perform(get(path, id)).andExpect(status().isUnauthorized());
        mvc.perform(get(path, id).header("Authorization", "Bearer fictional-agent")).andExpect(status().isForbidden());
        mvc.perform(get(path, "invalid").header("Authorization", admin)).andExpect(status().isBadRequest());
        mvc.perform(get(path, id).header("Authorization", admin)).andExpect(status().isNotFound());
        var actual = List.of(new LedgerSnapshot("S1", "OP-B", "TX-A", CompensationEntryType.CAPTURE,
                LedgerSnapshot.Direction.DEBIT, LedgerSnapshot.TransactionStatus.CAPTUREE, BigDecimal.TEN, "MAD", NOW));
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> {
            classification.classify(id, DAY, actual, NOW);
            assertThat(reports.findByBatch_IdAndCurrency(id, "MAD")).isPresent();
            status.setRollbackOnly();
        });
        assertThat(reports.findByBatch_IdAndCurrency(id, "MAD")).isEmpty();
        tx.executeWithoutResult(status -> classification.classify(id, DAY, actual, NOW));
        mvc.perform(get(path, id).header("Authorization", admin))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.batchId").value(id.toString()))
                .andExpect(jsonPath("$.currency").value("MAD"))
                .andExpect(jsonPath("$.matchedCount").value(0))
                .andExpect(jsonPath("$.discrepancyCount").value(2))
                .andExpect(jsonPath("$.capturedExpected").value(2246))
                .andExpect(jsonPath("$.capturedActual").value(1000))
                .andExpect(jsonPath("$.refundedExpected").value(0))
                .andExpect(jsonPath("$.refundedActual").value(0))
                .andExpect(jsonPath("$.totalExpected").value(2246))
                .andExpect(jsonPath("$.totalActual").value(1000))
                .andExpect(jsonPath("$.totalDifference").value(-1246));
    }

    @Test
    void reportNeverInventsCurrencyCombinesCurrenciesOrTruncatesTotals() throws Exception {
        String path = "/api/reconciliation/batches/{id}/report";
        String admin = "Bearer fictional-admin";
        when(batchAdmins.requireAdmin("fictional-admin")).thenReturn(UUID.randomUUID());
        var tx = new TransactionTemplate(transactions);
        var empty = runningBatch(List.of());
        tx.executeWithoutResult(status -> classification.classify(empty.getId(), DAY, List.of(), NOW));
        mvc.perform(get(path, empty.getId()).header("Authorization", admin)).andExpect(status().isNotFound());
        var mixed = runningBatch(List.of(entry(BigDecimal.ONE)));
        var actual = new LedgerSnapshot("S1", "OP-B", "TX-A", CompensationEntryType.CAPTURE,
                LedgerSnapshot.Direction.DEBIT, LedgerSnapshot.TransactionStatus.CAPTUREE, BigDecimal.ONE, "EUR", NOW);
        tx.executeWithoutResult(status -> classification.classify(mixed.getId(), DAY, List.of(actual), NOW));
        assertThat(reports.findByBatch_IdAndCurrency(mixed.getId(), "EUR").orElseThrow().getTotalActual())
                .isEqualByComparingTo("1");
        assertThat(reports.findByBatch_IdAndCurrency(mixed.getId(), "MAD").orElseThrow().getDiscrepancyCount()).isOne();
        mvc.perform(get(path, mixed.getId()).header("Authorization", admin)).andExpect(status().isConflict());
        var large = runningBatch();
        reports.saveAndFlush(new ReconciliationReport(large, "MAD", new BigDecimal("92233720368547758.08"),
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 0, 1, NOW));
        mvc.perform(get(path, large.getId()).header("Authorization", admin)).andExpect(status().isConflict());
    }

    private UUID detectedDiscrepancy() {
        var batch = runningBatch(List.of(entry(BigDecimal.ONE)));
        return new TransactionTemplate(transactions).execute(tx ->
                classification.classify(batch.getId(), DAY, List.of(), Instant.EPOCH)
                        .discrepancies().getFirst().getId());
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder resolution(
            UUID id, String key, String comment) {
        return post("/api/reconciliation/discrepancies/{id}/resolution", id)
                .header("Idempotency-Key", key).contentType("application/json")
                .content("{\"comment\":\"" + comment + "\"}");
    }

    @Test
    void resolutionRequiresAdminJustificationAndStableKeyAndNeverReturnsComment() throws Exception {
        var id = detectedDiscrepancy();
        UUID actor = UUID.randomUUID();
        String admin = "Bearer fictional-admin";
        String key = "resolution-key-001";
        when(batchAdmins.requireAdmin("fictional-admin")).thenReturn(actor);
        when(batchAdmins.requireAdmin("fictional-client"))
                .thenThrow(new ma.cartati.reconciliation.security.CompensationSecurityConfiguration.Forbidden());
        mvc.perform(resolution(id, key, "Checked")).andExpect(status().isUnauthorized());
        mvc.perform(resolution(id, key, "Checked").header("Authorization","Bearer fictional-client"))
                .andExpect(status().isForbidden());
        mvc.perform(resolution(id, key, "  ").header("Authorization", admin)).andExpect(status().isBadRequest());
        mvc.perform(resolution(id, "short", "Checked").header("Authorization", admin)).andExpect(status().isBadRequest());
        mvc.perform(resolution(UUID.randomUUID(), key, "Checked").header("Authorization", admin))
                .andExpect(status().isNotFound());
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(resolution(id, key, "Checked").header("Authorization", admin))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RESOLVED"))
                    .andExpect(jsonPath("$.comment").doesNotExist()).andExpect(jsonPath("$.actorId").doesNotExist());
        }
        mvc.perform(resolution(id, key, "Changed").header("Authorization", admin)).andExpect(status().isConflict());
        mvc.perform(resolution(id, key + "-2", "Checked").header("Authorization", admin)).andExpect(status().isConflict());
        UUID other = detectedDiscrepancy();
        mvc.perform(resolution(other, key, "Checked").header("Authorization", admin)).andExpect(status().isConflict());
        assertThat(discrepancies.findById(other).orElseThrow().getStatus()).isEqualTo(DiscrepancyStatus.DETECTED);
        assertThat(jdbc.queryForObject("SELECT actor_id FROM discrepancy_resolutions WHERE discrepancy_id = ?",
                UUID.class, id)).isEqualTo(actor);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM discrepancy_resolutions WHERE discrepancy_id = ?", id))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE reconciliation_discrepancies SET status='DETECTED' WHERE id=?", id))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void resolutionRollsBackAndConcurrentReplaysWriteOnlyOneProof() throws Exception {
        var id = detectedDiscrepancy();
        var admin = UUID.randomUUID();
        String key = "concurrent-resolution-01";
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            discrepancyService.resolve(id, admin, key, "Confirmed");
            tx.setRollbackOnly();
        });
        assertThat(discrepancies.findById(id).orElseThrow().getStatus()).isEqualTo(DiscrepancyStatus.DETECTED);
        assertThat(jdbc.queryForObject("SELECT count(discrepancy_id) FROM discrepancy_resolutions WHERE discrepancy_id=?",
                Integer.class, id)).isZero();
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<DiscrepancyStatus> task = () -> {
                barrier.await(10, TimeUnit.SECONDS);
                return discrepancyService.resolve(id, admin, key, "Confirmed").status();
            };
            var first = pool.submit(task);
            var second = pool.submit(task);
            assertThat(first.get(20, TimeUnit.SECONDS)).isEqualTo(DiscrepancyStatus.RESOLVED);
            assertThat(second.get(20, TimeUnit.SECONDS)).isEqualTo(DiscrepancyStatus.RESOLVED);
        }
        assertThat(jdbc.queryForObject("SELECT count(discrepancy_id) FROM discrepancy_resolutions WHERE discrepancy_id=?",
                Integer.class, id)).isOne();
    }

    private static CompensationEntry.Input entry(BigDecimal amount) {
        return new CompensationEntry.Input("OP-B", "TX-A", amount, "MAD", CompensationEntryType.CAPTURE);
    }

    @Test
    void importsDuplicatesAndReplaysHistoricalReceiptAfterValidation() throws Exception {
        authorizeSwitch();
        var body = payload("http-duplicate", "[%s,%s]".formatted(jsonEntry(0), jsonEntry(0)));
        mvc.perform(importRequest(body, "http-original-key")).andExpect(status().isCreated())
                .andExpect(header().string("X-Correlation-ID", "fictitious-correlation"))
                .andExpect(jsonPath("$.fileId").value("http-duplicate"))
                .andExpect(jsonPath("$.status").value("RECEIVED"));
        new TransactionTemplate(transactions).executeWithoutResult(tx ->
                files.findByFileId("http-duplicate").orElseThrow().validate());
        mvc.perform(importRequest(body, "http-original-key")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("RECEIVED"));
        mvc.perform(importRequest(body, "http-alias-key-001")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("RECEIVED"));
        var changed = payload("http-duplicate", "[%s,%s]".formatted(jsonEntry(0), jsonEntry(1)));
        mvc.perform(importRequest(changed, "http-other-key-001")).andExpect(status().isConflict());
        mvc.perform(importRequest(payload("different-file", "[]"), "http-alias-key-001"))
                .andExpect(status().isConflict());
        assertThat(entries.findByFile_FileIdOrderByPositionAsc("http-duplicate", PageRequest.of(0, 10)))
                .extracting(CompensationEntry::getAmount).containsExactly(new BigDecimal("0.00"), new BigDecimal("0.00"));
    }

    @Test
    void validatesHttpAndAcceptsEmptySimulationFiles() throws Exception {
        authorizeSwitch();
        var body = payload("empty-simulation", "[]");
        mvc.perform(importRequest(body, "http-empty-key-001")).andExpect(status().isCreated());
        var badBody = payload("http-invalid", "[" + jsonEntry(1) + "]");
        for (String value : List.of(
                badBody.replace("\"amount\":1", "\"amount\":\"1\""),
                badBody.replace("\"amount\":1", "\"amount\":1.0"),
                badBody.replace("\"amount\":1", "\"amount\":-1"),
                badBody.replace("\"amount\":1", "\"amount\":9223372036854775808"),
                badBody.replace("\"CAPTURE\"", "0"),
                badBody.replace("\"CAPTURE\"", "\"DEPOSIT\""),
                badBody.replace("\"MAD\"", "\"MA\""),
                badBody.replace("\"TX-A\"", "123"),
                badBody.replace("2026-12-30", "2026-02-30"),
                badBody.replace("\"http-invalid\"", "\"\""),
                payload("http-invalid", "[null]"),
                payload("http-invalid", "null"))) {
            mvc.perform(importRequest(value, "http-invalid-key1")).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mvc.perform(importRequest(badBody, "short")).andExpect(status().isBadRequest());
        mvc.perform(importRequest(badBody, "http-invalid-key1").header("Idempotency-Key", "duplicate-key-01"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/compensation/files").header("Authorization", "Bearer fictional-switch")
                        .header("Idempotency-Key", "http-invalid-key1").contentType("application/json").content(badBody))
                .andExpect(status().isBadRequest());
        when(switchAuthenticator.authenticate("fictional-switch")).thenReturn(CompensationSwitchAuthenticator.Result.INVALID);
        mvc.perform(importRequest(badBody, "http-invalid-key1")).andExpect(status().isUnauthorized());
        when(switchAuthenticator.authenticate("fictional-switch")).thenReturn(CompensationSwitchAuthenticator.Result.FORBIDDEN);
        mvc.perform(importRequest(badBody, "http-invalid-key1")).andExpect(status().isForbidden());
        assertThat(files.findByFileId("http-invalid")).isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void concurrentImportsCommitOnceAndRejectDivergentReuse(boolean identical) throws Exception {
        authorizeSwitch();
        var barrier = new CyclicBarrier(2);
        doAnswer(invocation -> {
            barrier.await(15, TimeUnit.SECONDS);
            return CompensationSwitchAuthenticator.Result.AUTHORIZED;
        }).when(switchAuthenticator).authenticate("fictional-switch");
        var fileId = "http-concurrent-" + identical;
        var key = "http-concurrent-key-" + identical;
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> mvc.perform(importRequest(payload(fileId, "[" + jsonEntry(1) + "]"),
                    key)).andReturn().getResponse().getStatus());
            var second = executor.submit(() -> mvc.perform(importRequest(payload(fileId, "[" + jsonEntry(identical ? 1 : 2) + "]"),
                    key)).andReturn().getResponse().getStatus());
            assertThat(List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(201, identical ? 201 : 409);
        }
        assertThat(entries.findByFile_FileIdOrderByPositionAsc(fileId, PageRequest.of(0, 10))).hasSize(1);
    }

    @Test
    void rollsBackFileAndLinesWhenReceiptBindingCannotBeWritten() throws Exception {
        authorizeSwitch();
        String auditCount = "SELECT count(*) FROM reconciliation_audit_events WHERE action = 'FILE_IMPORTED'";
        Long before = jdbc.queryForObject(auditCount, Long.class);
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("fixture"))
                .when(importKeys).insert(anyString(), any(UUID.class), anyString());
        mvc.perform(importRequest(payload("http-rollback", "[" + jsonEntry(5) + "]"), "http-rollback-key-01"))
                .andExpect(status().isServiceUnavailable());
        assertThat(files.findByFileId("http-rollback")).isEmpty();
        assertThat(entries.findByFile_FileIdOrderByPositionAsc("http-rollback", PageRequest.of(0, 10))).isEmpty();
        assertThat(jdbc.queryForObject(auditCount, Long.class)).isEqualTo(before);
    }

    private void authorizeSwitch() {
        when(switchAuthenticator.authenticate("fictional-switch")).thenReturn(CompensationSwitchAuthenticator.Result.AUTHORIZED);
    }

    @Test
    void verifiesExactHttpBytesAndTimestampBeforeImport() throws Exception {
        authorizeSwitch();
        String id = "signed-http";
        String key = "signed-http-key-001";
        String body = payload(id, "[]");
        byte[] raw = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] modified = (" " + body).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        mvc.perform(importRequest(body, key).content(modified)).andExpect(status().isBadRequest());
        mvc.perform(importRequest(body, key).header("X-Switch-Checksum", IntegrityFixtures.checksum(raw)))
                .andExpect(status().isBadRequest());
        mvc.perform(signedRequest(raw, key, "2026-12-30T12:00:01Z", IntegrityFixtures.checksum(raw),
                        IntegrityFixtures.signature("2026-12-30T12:00:00Z", raw)))
                .andExpect(status().isBadRequest());
        mvc.perform(signedRequest(raw, key, "2026-12-30T12:00:00Z", IntegrityFixtures.checksum(modified),
                        IntegrityFixtures.signature("2026-12-30T12:00:00Z", raw)))
                .andExpect(status().isBadRequest());
        assertThat(files.findByFileId(id)).isEmpty();
        mvc.perform(importRequest(body, key)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("RECEIVED"));
        mvc.perform(importRequest(" " + body, key)).andExpect(status().isCreated());
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder importRequest(String body, String key)
            throws java.security.GeneralSecurityException {
        var raw = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String timestamp = "2026-12-30T12:00:00Z";
        return signedRequest(raw, key, timestamp, IntegrityFixtures.checksum(raw), IntegrityFixtures.signature(timestamp, raw));
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder signedRequest(
            byte[] body, String key, String timestamp, String checksum, String signature) {
        return post("/api/compensation/files").contentType("application/json")
                .header("Authorization", "Bearer fictional-switch").header("Idempotency-Key", key)
                .header("X-Switch-Timestamp", timestamp).header("X-Switch-Checksum", checksum)
                .header("X-Switch-Signature", signature)
                .header("X-Correlation-ID", "fictitious-correlation").content(body);
    }

    private static String payload(String file, String rows) {
        return """
                {"fileId":"%s","businessDate":"2026-12-30","entries":%s}
                """.formatted(file, rows);
    }

    private static String jsonEntry(int cents) {
        return """
                {"operationId":"OP-B","transactionId":"TX-A","amount":%d,"currency":"MAD","type":"CAPTURE"}
                """.formatted(cents);
    }
}
