package ma.cartati.issuer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class IssuerCoreApplicationTests extends IsolatedH2IntegrationTest {

    @Autowired
    private MockMvc mvc;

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
