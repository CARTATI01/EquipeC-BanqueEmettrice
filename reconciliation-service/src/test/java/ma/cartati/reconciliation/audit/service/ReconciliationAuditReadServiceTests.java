package ma.cartati.reconciliation.audit.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.UUID;
import ma.cartati.reconciliation.audit.repository.ReconciliationAuditRepository;
import ma.cartati.reconciliation.audit.repository.ReconciliationAuditRepository.Filter;
import ma.cartati.reconciliation.integration.client.BatchAdminUserService;
import ma.cartati.reconciliation.security.CompensationSecurityConfiguration.Forbidden;
import org.junit.jupiter.api.Test;

class ReconciliationAuditReadServiceTests {
    private final BatchAdminUserService users = mock(BatchAdminUserService.class);
    private final ReconciliationAuditRepository events = mock(ReconciliationAuditRepository.class);
    private final ReconciliationAuditReadService reader = new ReconciliationAuditReadService(users, events);
    private final Filter filter = new Filter(null, null, null, null, null, null, null, null);

    @Test
    void refusesNonAdminBeforeReadingTheJournal() {
        when(users.requireAdmin("fictional-client")).thenThrow(new Forbidden());
        assertThatThrownBy(() -> reader.list("fictional-client", filter, 0, 20)).isInstanceOf(Forbidden.class);
        verifyNoInteractions(events);
    }

    @Test
    void rejectsUnboundedPagesBeforeReadingTheJournal() {
        when(users.requireAdmin("fictional-admin")).thenReturn(UUID.randomUUID());
        assertThatThrownBy(() -> reader.list("fictional-admin", filter, 0, 101))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(events);
    }
}
