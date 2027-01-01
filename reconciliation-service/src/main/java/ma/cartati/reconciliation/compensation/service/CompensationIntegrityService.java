package ma.cartati.reconciliation.compensation.service;

import jakarta.validation.Validator;
import java.math.BigInteger;
import java.util.HashMap;
import ma.cartati.reconciliation.compensation.enums.CompensationEntryType;
import ma.cartati.reconciliation.compensation.enums.CompensationFileStatus;
import ma.cartati.reconciliation.compensation.repository.CompensationFileRepository;
import ma.cartati.reconciliation.compensation.service.CompensationIntegrityDecoder.Evidence;
import ma.cartati.reconciliation.compensation.service.CompensationIntegrityDecoder.Totals;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CompensationIntegrityService {
    private static final Totals ZERO = new Totals(BigInteger.ZERO, BigInteger.ZERO);
    private final CompensationFileRepository files;
    private final ObjectProvider<CompensationIntegrityDecoder> decoders;
    private final ObjectProvider<CompensationIntegrityCryptography> verifiers;
    private final Validator validator;

    CompensationIntegrityService(CompensationFileRepository files, ObjectProvider<CompensationIntegrityDecoder> decoders,
            ObjectProvider<CompensationIntegrityCryptography> verifiers, Validator validator) {
        this.files = files;
        this.decoders = decoders;
        this.verifiers = verifiers;
        this.validator = validator;
    }

    @Transactional
    public CompensationFileStatus validate(String fileId, byte[] envelope) {
        var decoder = decoders.getIfUnique();
        var verifier = verifiers.getIfUnique();
        if (decoder == null || verifier == null) {
            throw new IllegalStateException("Compensation integrity verification unavailable");
        }
        var evidence = decoder.decode(envelope);
        if (evidence == null || evidence.content() == null || !validator.validate(evidence.content()).isEmpty()
                || !fileId.equals(evidence.content().fileId())) {
            throw new InvalidCompensationIntegrity();
        }
        verifier.verify(evidence);
        verifyTotals(evidence);

        var file = files.findByFileIdForUpdate(fileId).orElseThrow(InvalidCompensationIntegrity::new);
        if (file.getStatus() == CompensationFileStatus.REJECTED
                || !CompensationContentHash.of(file).equals(CompensationContentHash.of(evidence.content()))) {
            throw new InvalidCompensationIntegrity();
        }
        if (file.getStatus() == CompensationFileStatus.RECEIVED) {
            file.validate();
        }
        return file.getStatus();
    }

    public void verifyHttp(byte[] body, String timestamp, String checksum, String signature) {
        var verifier = verifiers.getIfUnique();
        if (verifier == null) {
            throw new ma.cartati.reconciliation.security.CompensationSecurityConfiguration.Unavailable();
        }
        verifier.verifyHttp(body, timestamp, checksum, signature);
    }

    static void verifyTotals(Evidence evidence) {
        var entries = evidence.content().entries();
        if (entries.size() != evidence.lineCount()) {
            throw new InvalidCompensationIntegrity();
        }
        var actual = new HashMap<String, Totals>();
        for (var entry : entries) {
            var total = actual.getOrDefault(entry.currency(), ZERO);
            var cents = BigInteger.valueOf(entry.amount());
            var next = entry.type() == CompensationEntryType.CAPTURE
                    ? new Totals(total.captures().add(cents), total.refunds())
                    : new Totals(total.captures(), total.refunds().add(cents));
            actual.put(entry.currency(), next);
        }
        if (!actual.equals(evidence.totals())) {
            throw new InvalidCompensationIntegrity();
        }
    }
}
