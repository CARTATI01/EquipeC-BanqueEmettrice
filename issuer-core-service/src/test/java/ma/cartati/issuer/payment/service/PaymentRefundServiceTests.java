package ma.cartati.issuer.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import ma.cartati.issuer.idempotency.service.IdempotencyService;
import ma.cartati.issuer.ledger.repository.LedgerEntryRepository;
import ma.cartati.issuer.ledger.service.LedgerEntryService;
import ma.cartati.issuer.payment.dto.request.RefundRequest;
import ma.cartati.issuer.payment.dto.response.DecisionResponse;
import ma.cartati.issuer.payment.enums.PaymentStatus;
import ma.cartati.issuer.payment.repository.PaymentTransactionRepository;
import ma.cartati.issuer.payment.repository.RefundRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PaymentRefundServiceTests {
    @Test
    void storedResponseBypassesFinancialWorkAndRequestUsesOnlyCanonicalFields() {
        var payments = mock(PaymentTransactionRepository.class);
        var refunds = mock(RefundRepository.class);
        var sources = mock(FundingSourceRepository.class);
        var entries = mock(LedgerEntryRepository.class);
        var ledger = mock(LedgerEntryService.class);
        var idempotency = mock(IdempotencyService.class);
        var service = new PaymentRefundService(payments, refunds, sources, entries, ledger, idempotency,
                new ObjectMapper(), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        when(idempotency.executeSerializedInCurrentTransaction(any(), any()))
                .thenReturn(new IdempotencyService.Response(200, """
                        {"transactionId":"tx-test","status":"CAPTUREE"}
                        """));
        var result = service.refund("tx-test", new RefundRequest("ref-test", 15001, "MAD"),
                "test-switch", "refund-test-key-01");
        assertThat(result).isEqualTo(new DecisionResponse("tx-test", PaymentStatus.CAPTUREE, null, null));
        var request = ArgumentCaptor.forClass(IdempotencyService.Request.class);
        verify(idempotency).executeSerializedInCurrentTransaction(request.capture(), any());
        assertThat(request.getValue().canonicalRequest()).isEqualTo("[\"tx-test\",\"ref-test\",15001,\"MAD\"]");
        assertThat(request.getValue().operationType()).isEqualTo("PAYMENT_REFUND");
        verifyNoInteractions(payments, refunds, sources, entries, ledger);
    }
}
