package ma.cartati.reconciliation.compensation.service;

import jakarta.validation.Validator;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent.Actor;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent.Resource;
import ma.cartati.reconciliation.audit.enums.AuditAction;
import ma.cartati.reconciliation.audit.enums.AuditOutcome;
import ma.cartati.reconciliation.audit.service.ReconciliationAuditWriter;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent.Reason;
import ma.cartati.reconciliation.compensation.entity.CompensationFile;
import ma.cartati.reconciliation.compensation.enums.CompensationFileStatus;
import ma.cartati.reconciliation.compensation.repository.CompensationFileRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CompensationIntegrityService {
    private final CompensationFileRepository files;
    private final ObjectProvider<CompensationIntegrityDecoder> decoders;
    private final ObjectProvider<CompensationIntegrityCryptography> verifiers;
    private final Validator validator;
    private final ReconciliationAuditWriter audit;

    CompensationIntegrityService(CompensationFileRepository files, ObjectProvider<CompensationIntegrityDecoder> decoders,
            ObjectProvider<CompensationIntegrityCryptography> verifiers, Validator validator, ReconciliationAuditWriter audit) {
        this.audit = audit;
        this.files = files;
        this.decoders = decoders;
        this.verifiers = verifiers;
        this.validator = validator;
    }

    @Transactional(noRollbackFor = InvalidCompensationIntegrity.class)
    public CompensationFileStatus validate(String fileId, byte[] envelope) {
        try {
            return validateFile(fileId, envelope);
        } catch (InvalidCompensationIntegrity failure) {
            var resourceId = files.findByFileId(fileId).map(CompensationFile::getId).orElse(null);
            audit.record(Actor.SYSTEM, null, AuditAction.FILE_VALIDATION_REJECTED, Resource.COMPENSATION_FILE,
                    resourceId, AuditOutcome.REJECTED, Reason.INVALID_INTEGRITY);
            throw failure;
        }
    }

    private CompensationFileStatus validateFile(String fileId, byte[] envelope) {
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
        var file = files.findByFileIdForUpdate(fileId).orElseThrow(InvalidCompensationIntegrity::new);
        var persisted = CompensationContentHash.contentOf(file);
        if (file.getStatus() == CompensationFileStatus.REJECTED
                || !persisted.equals(evidence.content())) {
            throw new InvalidCompensationIntegrity();
        }
        CompensationBusinessSummary.calculate(persisted.entries()).verify(evidence);
        if (file.getStatus() == CompensationFileStatus.RECEIVED) {
            file.validate();
            audit.record(Actor.SYSTEM, null, AuditAction.FILE_VALIDATED, Resource.COMPENSATION_FILE,
                    file.getId(), AuditOutcome.SUCCESS, null);
        }
        return file.getStatus();
    }

    @Transactional(noRollbackFor = InvalidCompensationIntegrity.class)
    public void verifyHttp(byte[] body, String timestamp, String checksum, String signature) {
        var verifier = verifiers.getIfUnique();
        if (verifier == null) {
            throw new ma.cartati.reconciliation.security.CompensationSecurityConfiguration.Unavailable();
        }
        try {
            verifier.verifyHttp(body, timestamp, checksum, signature);
        } catch (InvalidCompensationIntegrity failure) {
            audit.record(Actor.SWITCH, null, AuditAction.FILE_VALIDATION_REJECTED, Resource.COMPENSATION_FILE,
                    null, AuditOutcome.REJECTED, Reason.INVALID_INTEGRITY);
            throw failure;
        }
    }

}
