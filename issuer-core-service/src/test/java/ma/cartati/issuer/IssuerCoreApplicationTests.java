package ma.cartati.issuer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ma.cartati.issuer.account.entity.BankAccount;
import ma.cartati.issuer.account.enums.AccountClosureReason;
import ma.cartati.issuer.account.service.AccountStatusException;
import ma.cartati.issuer.account.service.BankAccountService;
import ma.cartati.issuer.integration.UserServiceClient.UserProfile;
import ma.cartati.issuer.integration.UserServiceClient;
import ma.cartati.issuer.audit.enums.AuditBusinessReason;
import ma.cartati.issuer.account.repository.BankAccountNumberGenerator;
import ma.cartati.issuer.account.repository.BankAccountRepository;
import ma.cartati.issuer.audit.entity.AuditEvent;
import ma.cartati.issuer.audit.enums.AuditAction;
import ma.cartati.issuer.audit.enums.AuditActorRole;
import ma.cartati.issuer.audit.enums.AuditOutcome;
import ma.cartati.issuer.audit.enums.AuditResourceType;
import ma.cartati.issuer.audit.repository.AuditEventFilter;
import ma.cartati.issuer.audit.repository.AuditEventRepository;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.data.domain.PageRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

@SpringBootTest(properties = "RECONCILIATION_LEDGER_JWT_SECRET=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class IssuerCoreApplicationTests extends IsolatedH2IntegrationTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void internalLedgerAcceptsOnlyTheReconciliationIdentity() throws Exception {
        var expiry = Instant.now().plusSeconds(120);
        var valid = ledgerToken("issuer-core-service", "ROLE_RECONCILIATION", expiry, (byte) 0);
        mvc.perform(get("/api/internal/ledger").param("businessDate", "2080-02-01")
                        .header("X-Correlation-ID", "test-correlation").header("Authorization", "Bearer " + valid))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        for (String token : List.of("user-session-token",
                ledgerToken("issuer-core-service", "ROLE_RECONCILIATION", expiry, (byte) 1),
                ledgerToken("issuer-core-service", "ROLE_RECONCILIATION", Instant.EPOCH, (byte) 0))) {
            mvc.perform(get("/api/internal/ledger").param("businessDate", "2080-02-01")
                            .header("X-Correlation-ID", "test-correlation").header("Authorization", "Bearer " + token))
                    .andExpect(status().isUnauthorized());
        }
        for (String token : List.of(ledgerToken("reconciliation-service", "ROLE_RECONCILIATION", expiry, (byte) 0),
                ledgerToken("issuer-core-service", "ROLE_SWITCH", expiry, (byte) 0))) {
            mvc.perform(get("/api/internal/ledger").param("businessDate", "2080-02-01")
                            .header("X-Correlation-ID", "test-correlation").header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/internal/ledger").param("businessDate", "2080-02-31")
                        .header("X-Correlation-ID", "test-correlation").header("Authorization", "Bearer " + valid))
                .andExpect(status().isBadRequest());
    }

    private static String ledgerToken(String audience, String role, Instant expiration, byte firstByte) throws Exception {
        var claims = new com.nimbusds.jwt.JWTClaimsSet.Builder()
                .issuer("cartati-reconciliation").subject("reconciliation-service").audience(audience)
                .claim("role", role).claim("token_type", "SERVICE").expirationTime(java.util.Date.from(expiration)).build();
        var key = new byte[32];
        key[0] = firstByte;
        var jwt = new com.nimbusds.jwt.SignedJWT(new com.nimbusds.jose.JWSHeader(com.nimbusds.jose.JWSAlgorithm.HS256), claims);
        jwt.sign(new com.nimbusds.jose.crypto.MACSigner(key));
        return jwt.serialize();
    }

    @Test
    void accountHistoryEnforcesOwnershipAndAuditsAgentAndAuthenticatedDenials() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID agent = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID closed = new TransactionTemplate(transactionManager).execute(status -> {
            var account = new BankAccount(owner, numbers.nextAccountNumber(), agent, Instant.EPOCH);
            account.close(agent, Instant.EPOCH);
            return accounts.save(account).getId();
        });
        when(users.currentUser("operations-owner")).thenReturn(new UserProfile(owner, "CLIENT"));
        when(users.currentUser("operations-other")).thenReturn(new UserProfile(other, "CLIENT"));
        when(users.currentUser("operations-agent")).thenReturn(new UserProfile(agent, "AGENT"));
        when(users.currentUser("operations-admin")).thenReturn(new UserProfile(admin, "ADMIN"));
        String path = "/api/accounts/{id}/operations";
        mvc.perform(get(path, closed)).andExpect(status().isUnauthorized());
        mvc.perform(get(path, closed).header("Authorization", "Bearer operations-admin"))
                .andExpect(status().isForbidden());
        for (UUID account : List.of(closed, UUID.randomUUID())) {
            mvc.perform(get(path, account).header("Authorization", "Bearer operations-other"))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"))
                    .andExpect(jsonPath("$.message").value("Compte introuvable"));
        }
        mvc.perform(get(path, closed).header("Authorization", "Bearer operations-owner").param("page", "-1"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(path, closed).header("Authorization", "Bearer operations-owner").param("size", "101"))
                .andExpect(status().isBadRequest());
        for (String token : List.of("operations-owner", "operations-agent")) {
            mvc.perform(get(path, closed).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.page").value(0))
                    .andExpect(jsonPath("$.size").value(20)).andExpect(jsonPath("$.totalElements").value(0))
                    .andExpect(jsonPath("$.content").isEmpty());
        }
        assertThat(jdbc.queryForList("""
                SELECT outcome FROM audit_events WHERE resource_id = ? AND action = 'ACCOUNT_OPERATIONS_VIEW'
                """, String.class, closed)).containsExactlyInAnyOrder("SUCCESS", "REJECTED", "REJECTED");
    }

    @Test
    void depositHttpUsesTheContractAndRejectsUnauthorizedRolesAndInvalidMoney() throws Exception {
        UUID agent = UUID.randomUUID();
        UUID id = new TransactionTemplate(transactionManager).execute(status -> accounts.save(
                new BankAccount(UUID.randomUUID(), numbers.nextAccountNumber(), agent, Instant.EPOCH)).getId());
        when(users.currentUser("deposit-agent")).thenReturn(new UserProfile(agent, "AGENT"));
        when(users.currentUser("deposit-client")).thenReturn(new UserProfile(UUID.randomUUID(), "CLIENT"));
        when(users.currentUser("deposit-admin")).thenReturn(new UserProfile(UUID.randomUUID(), "ADMIN"));
        String body = "{\"operationId\":\"deposit-http\",\"amount\":123,\"currency\":\"MAD\"}";
        for (String role : List.of("deposit-client", "deposit-admin")) {
            mvc.perform(depositRequest(id, role, body)).andExpect(status().isForbidden());
        }
        for (String invalid : List.of("0", "-1", "1.0", "9223372036854775808", "null", "\"123\"")) {
            mvc.perform(depositRequest(id, "deposit-agent", body.replace("123", invalid)))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mvc.perform(depositRequest(id, "deposit-agent", body.replace("MAD", "EUR")))
                .andExpect(status().isBadRequest());
        mvc.perform(depositRequest(id, "deposit-agent", body)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.accountId").value(id.toString()))
                .andExpect(jsonPath("$.fundingSourceId").value(id.toString()))
                .andExpect(jsonPath("$.operationId").value("deposit-http"))
                .andExpect(jsonPath("$.type").value("DEPOSIT")).andExpect(jsonPath("$.direction").value("CREDIT"))
                .andExpect(jsonPath("$.amount").value(123)).andExpect(jsonPath("$.currency").value("MAD"))
                .andExpect(jsonPath("$.transactionId").doesNotExist());
        assertThat(accounts.findById(id).orElseThrow().getBookedBalance()).isEqualByComparingTo("1.23");
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder depositRequest(
            UUID accountId, String token, String body) {
        return post("/api/accounts/{id}/deposits", accountId).header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", "deposit-http-test-key").contentType("application/json").content(body);
    }

    @Autowired
    private ma.cartati.issuer.ledger.service.LedgerEntryService ledger;

    @Test
    void ledgerPersistsExactCentsOnH2() {
        UUID id = new TransactionTemplate(transactionManager).execute(status -> accounts.save(
                new BankAccount(UUID.randomUUID(), numbers.nextAccountNumber(), UUID.randomUUID(), Instant.EPOCH)).getId());
        UUID entry = new TransactionTemplate(transactionManager).execute(status -> {
            var source = fundingSources.findByIdForUpdate(id).orElseThrow();
            source.credit(new BigDecimal("1.23"));
            return ledger.record(source, "h2-ledger-fixture", null, new BigDecimal("1.23"),
                    ma.cartati.issuer.ledger.enums.LedgerEntryType.DEPOSIT, null, Instant.EPOCH).getId();
        });
        assertThat(jdbc.queryForObject("SELECT amount FROM ledger_entries WHERE id = ?", BigDecimal.class, entry))
                .isEqualByComparingTo("1.23");
    }

    @MockitoBean
    private UserServiceClient users;

    @Test
    void statusHttpPersistsOnlyOneSuccessAndAuditsAuthenticatedRefusalOnH2() throws Exception {
        UUID client = UUID.randomUUID();
        UUID agent = UUID.randomUUID();
        UUID id = new TransactionTemplate(transactionManager).execute(status -> {
            var account = new BankAccount(client, numbers.nextAccountNumber(), agent, Instant.EPOCH);
            account.credit(new BigDecimal("100.00"));
            account.reserve(new BigDecimal("20.00"));
            return accounts.save(account).getId();
        });
        when(users.currentUser("status-test-client")).thenReturn(new UserProfile(client, "CLIENT"));
        when(users.currentUser("status-test-agent")).thenReturn(new UserProfile(agent, "AGENT"));
        mvc.perform(blockRequest(id, "status-test-client"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(blockRequest(id, "status-test-agent")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.accountId").value(id.toString()))
                    .andExpect(jsonPath("$.status").value("BLOCKED"));
        }
        assertThat(jdbc.queryForList("""
                SELECT outcome FROM audit_events WHERE resource_id = ? AND action = 'ACCOUNT_BLOCKING'
                """, String.class, id)).containsExactlyInAnyOrder("REJECTED", "SUCCESS");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM idempotency_records WHERE actor_id = ?", Integer.class,
                agent.toString())).isEqualTo(1);
        var account = accounts.findById(id).orElseThrow();
        assertThat(account.getBookedBalance()).isEqualByComparingTo("100.00");
        assertThat(account.getReservedAmount()).isEqualByComparingTo("20.00");
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder blockRequest(UUID id,
                                                                                                         String token) {
        return patch("/api/accounts/{id}/block", id).header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", "h2-account-status-key").contentType("application/json")
                .content("{\"reason\":\"OPERATIONAL_REVIEW\"}");
    }

    @Test
    void openApiIsUnavailableOutsideLocal() throws Exception {
        for (String path : List.of("/swagger-ui.html", "/swagger-ui/index.html", "/v3/api-docs",
                "/v3/api-docs.yaml", "/v3/api-docs/swagger-config")) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
    }

    @Autowired
    private FundingSourceRepository fundingSources;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private BankAccountRepository accounts;

    @Autowired
    private BankAccountNumberGenerator numbers;

    @Autowired
    private AuditEventRepository auditEvents;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    @Transactional
    void persistsAuditProjectionAndEnforcesItsOutcomeConstraintOnH2() {
        UUID actor = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        auditEvents.insert(new AuditEvent(actor, AuditActorRole.AGENT, AuditAction.ACCOUNT_CLOSURE,
                AuditResourceType.BANK_ACCOUNT, target, null, null, now, AuditOutcome.SUCCESS,
                AuditBusinessReason.CUSTOMER_REQUEST));
        var filters = new AuditEventFilter(actor, null, null, null, null, null, null, now, now.plusSeconds(1));
        assertThat(auditEvents.find(filters, 0, 1)).singleElement().satisfies(event -> {
            assertThat(event.resourceId()).isEqualTo(target);
            assertThat(event.occurredAt()).isEqualTo(now);
        });
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO audit_events (id, actor_id, actor_role, action, resource_type, resource_id, occurred_at, outcome)
                VALUES (?, ?, 'AGENT', 'ACCOUNT_CLOSURE', 'BANK_ACCOUNT', ?, CURRENT_TIMESTAMP, 'FAILURE')
                """, UUID.randomUUID(), actor, target)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Autowired
    private BankAccountService bankAccounts;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void realConfigurationRefusesClosureWithoutCardAndOperationAdapters() {
        UUID agent = UUID.randomUUID();
        UUID id = new TransactionTemplate(transactionManager).execute(status -> accounts.save(
                new BankAccount(UUID.randomUUID(), numbers.nextAccountNumber(), agent,
                        Instant.parse("2026-01-01T00:00:00Z"))).getId());
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                new UserProfile(agent, "AGENT"), "fictional-bearer", List.of()));
        try {
            assertThatThrownBy(() -> bankAccounts.closeAccount(id, AccountClosureReason.CUSTOMER_REQUEST, "h2-closure-guard-key"))
                    .isInstanceOfSatisfying(AccountStatusException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(AccountStatusException.Code.ACCOUNT_OPERATION_UNAVAILABLE);
                        assertThat(failure.getStatusCode().value()).isEqualTo(503);
                    });
        } finally {
            SecurityContextHolder.clearContext();
        }
        assertThat(accounts.findById(id).orElseThrow().isActive()).isTrue();
        assertThat(jdbc.queryForObject("SELECT outcome FROM audit_events WHERE actor_id = ?", String.class, agent))
                .isEqualTo("FAILURE");
    }

    @Test
    void contextLoads() {
    }

    @Test
    @Transactional
    void fundingSourceLookupsReturnEmptyForAnUnknownId() {
        UUID id = UUID.randomUUID();
        assertThat(fundingSources.findById(id)).isEmpty();
        assertThat(fundingSources.findByIdForUpdate(id)).isEmpty();
    }

    @Test
    void fundingSourceWriteLockRequiresAnExistingTransaction() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> fundingSources.findByIdForUpdate(id))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    @Transactional
    void persistsABankAccountAndLoadsItAsAFundingSourceOnH2() {
        var account = new BankAccount(UUID.randomUUID(), numbers.nextAccountNumber(), UUID.randomUUID(),
                Instant.parse("2026-01-01T00:00:00Z"));
        entityManager.persist(account);
        entityManager.flush();
        entityManager.clear();

        assertThat(fundingSources.findById(account.getId())).hasValueSatisfying(source ->
                assertThat(source).isInstanceOfSatisfying(BankAccount.class, loaded -> {
                    assertThat(loaded.getAccountNumber()).isEqualTo(account.getAccountNumber());
                    assertThat(loaded.getHolderId()).isEqualTo(account.getHolderId());
                    assertThat(loaded.getAvailableBalance()).isZero();
                }));
    }

    @Test
    @Transactional
    void findsAccountsByIdNumberAndHolderWithStablePagination() {
        UUID holder = UUID.randomUUID();
        Instant opening = Instant.parse("2026-01-01T00:00:00Z");
        UUID agent = UUID.randomUUID();
        var older = accounts.save(new BankAccount(holder, numbers.nextAccountNumber(), agent, opening));
        var newer = accounts.save(new BankAccount(holder, numbers.nextAccountNumber(), agent, opening.plusSeconds(1)));
        var other = accounts.save(new BankAccount(UUID.randomUUID(), numbers.nextAccountNumber(), agent, opening));
        entityManager.flush();
        entityManager.clear();

        assertThat(newer.getAccountNumber()).matches("CPT-[0-9]{12}");
        assertThat(accounts.findById(newer.getId())).hasValueSatisfying(account ->
                assertThat(account.getAccountNumber()).isEqualTo(newer.getAccountNumber()));
        assertThat(accounts.findByAccountNumber(older.getAccountNumber())).hasValueSatisfying(account ->
                assertThat(account.getId()).isEqualTo(older.getId()));
        assertThat(accounts.findByHolderIdOrderByOpenedAtDescIdAsc(holder, PageRequest.of(0, 1)))
                .extracting(BankAccount::getId).containsExactly(newer.getId());
        assertThat(accounts.findByHolderIdOrderByOpenedAtDescIdAsc(holder, PageRequest.of(1, 1)))
                .extracting(BankAccount::getId).containsExactly(older.getId());
        assertThat(accounts.findByHolderIdOrderByOpenedAtDescIdAsc(other.getHolderId(), PageRequest.of(0, 10)))
                .extracting(BankAccount::getId).containsExactly(other.getId());
        assertThat(accounts.findById(UUID.randomUUID())).isEmpty();
        assertThat(accounts.findByAccountNumber("CPT-000000000000")).isEmpty();
    }
}
