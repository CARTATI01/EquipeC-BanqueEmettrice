package ma.cartati.issuer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.account.entity.BankAccount;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("test")
class IssuerCoreApplicationTests extends IsolatedH2IntegrationTest {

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
                AuditResourceType.BANK_ACCOUNT, target, null, null, now, AuditOutcome.SUCCESS));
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
        var account = new BankAccount(UUID.randomUUID(), "CPT-000000000001", UUID.randomUUID(),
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
