package ma.cartati.reconciliation.compensation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import ma.cartati.reconciliation.compensation.dto.CompensationImportRequest;
import ma.cartati.reconciliation.compensation.enums.CompensationEntryType;
import ma.cartati.reconciliation.compensation.service.CompensationIntegrityDecoder.Evidence;
import ma.cartati.reconciliation.compensation.service.CompensationIntegrityDecoder.Totals;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class CompensationIntegrityTests {
    @Test
    void checksDigestAndMacIndependentlyAndRejectsModifiedSignedBytes() {
        var verifier = new CompensationIntegrityCryptography(IntegrityFixtures.secret());
        var evidence = IntegrityFixtures.evidence(request(List.of()), 0, Map.of());
        verifier.verify(evidence);
        byte[] wrongChecksum = evidence.checksum().clone();
        wrongChecksum[0] ^= 1;
        byte[] wrongMac = evidence.signature().clone();
        wrongMac[0] ^= 1;
        byte[] changed = evidence.signatureInput().clone();
        changed[0] ^= 1;
        for (var invalid : List.of(copy(evidence, wrongChecksum, evidence.signatureInput(), evidence.signature()),
                copy(evidence, evidence.checksum(), evidence.signatureInput(), wrongMac),
                copy(evidence, evidence.checksum(), changed, evidence.signature()))) {
            assertThatThrownBy(() -> verifier.verify(invalid)).isInstanceOf(InvalidCompensationIntegrity.class)
                    .hasMessage("Compensation integrity verification failed");
        }
    }

    @Test
    void verifiesPerCurrencyTotalsWithoutOverflowOrDeduplication() {
        var entry = new CompensationImportRequest.Entry("op", "txn", Long.MAX_VALUE, "MAD", CompensationEntryType.CAPTURE);
        var refund = new CompensationImportRequest.Entry("op", "txn", 3L, "USD", CompensationEntryType.REFUND);
        var body = request(List.of(entry, refund, entry));
        var totals = Map.of("MAD", new Totals(BigInteger.valueOf(Long.MAX_VALUE).multiply(BigInteger.TWO), BigInteger.ZERO),
                "USD", new Totals(BigInteger.ZERO, BigInteger.valueOf(3)));
        var summary = CompensationBusinessSummary.calculate(body.entries());
        summary.verify(IntegrityFixtures.evidence(body, 3, totals));
        assertThat(summary.byCurrency().get("MAD").net()).isEqualTo(BigInteger.valueOf(Long.MAX_VALUE).multiply(BigInteger.TWO));
        assertThat(summary.byCurrency().get("USD").net()).isEqualTo(BigInteger.valueOf(-3));
        var empty = request(List.of());
        CompensationBusinessSummary.calculate(empty.entries()).verify(IntegrityFixtures.evidence(empty, 0, Map.of()));
        assertThatThrownBy(() -> summary.verify(IntegrityFixtures.evidence(body, 2, totals)))
                .isInstanceOf(InvalidCompensationIntegrity.class);
        assertThatThrownBy(() -> summary.verify(IntegrityFixtures.evidence(body, 3, Map.of())))
                .isInstanceOf(InvalidCompensationIntegrity.class);
        var wrongRefund = Map.of("MAD", totals.get("MAD"), "USD", new Totals(BigInteger.ZERO, BigInteger.ONE));
        assertThatThrownBy(() -> summary.verify(IntegrityFixtures.evidence(body, 3, wrongRefund)))
                .isInstanceOf(InvalidCompensationIntegrity.class);
    }

    @Test
    void leavesVerificationDisabledByDefaultAndRejectsMissingDedicatedKey() {
        var runner = new ApplicationContextRunner().withUserConfiguration(CompensationIntegrityConfiguration.class);
        runner.run(context -> assertThat(context).doesNotHaveBean(CompensationIntegrityCryptography.class));
        runner.withPropertyValues("reconciliation.compensation.integrity.enabled=true")
                .run(context -> assertThat(context.getStartupFailure())
                        .hasRootCauseMessage("Invalid compensation HMAC configuration"));
    }

    private static CompensationImportRequest request(List<CompensationImportRequest.Entry> entries) {
        return new CompensationImportRequest("fictional-file", LocalDate.of(2026, 12, 30), entries);
    }

    private static Evidence copy(Evidence source, byte[] checksum, byte[] signatureInput, byte[] signature) {
        return new Evidence(source.content(), source.checksumInput(), checksum, signatureInput, signature,
                source.lineCount(), source.totals());
    }
}
