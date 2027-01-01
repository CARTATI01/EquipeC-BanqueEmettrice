package ma.cartati.reconciliation.compensation.service;

import java.math.BigDecimal;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent.Actor;
import ma.cartati.reconciliation.audit.entity.ReconciliationAuditEvent.Resource;
import ma.cartati.reconciliation.audit.enums.AuditAction;
import ma.cartati.reconciliation.audit.enums.AuditOutcome;
import ma.cartati.reconciliation.audit.service.ReconciliationAuditWriter;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import ma.cartati.reconciliation.compensation.dto.CompensationImportRequest;
import ma.cartati.reconciliation.compensation.dto.FileReceipt;
import ma.cartati.reconciliation.compensation.entity.CompensationEntry;
import ma.cartati.reconciliation.compensation.entity.CompensationFile;
import ma.cartati.reconciliation.compensation.enums.CompensationFileStatus;
import ma.cartati.reconciliation.compensation.repository.CompensationFileRepository;
import ma.cartati.reconciliation.compensation.repository.CompensationImportKeyRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CompensationImportService {
    private final CompensationFileRepository files;
    private final CompensationImportKeyRepository keys;
    private final TransactionTemplate transaction;
    private final ReconciliationAuditWriter audit;

    public CompensationImportService(CompensationFileRepository files, CompensationImportKeyRepository keys,
            PlatformTransactionManager transactions, ReconciliationAuditWriter audit) {
        this.audit = audit;
        this.files = files;
        this.keys = keys;
        transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Transactional(propagation = Propagation.NEVER)
    public FileReceipt receive(String key, CompensationImportRequest request) {
        var hash = CompensationContentHash.of(request);
        var keyHash = CompensationContentHash.key(key);
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                return transaction.execute(status -> apply(keyHash, request, hash));
            } catch (DataIntegrityViolationException failure) {
                if (!isConcurrentImport(failure) || attempt == 2) {
                    throw failure;
                }
                // The losing transaction has rolled back. Re-read the winning binding in a fresh transaction.
            }
        }
        throw new IllegalStateException("Compensation import unavailable");
    }

    private FileReceipt apply(String key, CompensationImportRequest request, String hash) {
        var binding = keys.find(key);
        if (binding.isPresent()) {
            if (!binding.get().fileId().equals(request.fileId()) || !binding.get().contentHash().equals(hash)) {
                throw new Conflict();
            }
            return receipt(request.fileId());
        }

        var existing = files.findByFileId(request.fileId());
        CompensationFile file;
        if (existing.isPresent()) {
            file = existing.get();
            if (!keys.findHash(file.getId()).orElseGet(() -> CompensationContentHash.of(file)).equals(hash)) {
                throw new Conflict();
            }
        } else {
            List<CompensationEntry.Input> entries = request.entries().stream()
                    .map(entry -> new CompensationEntry.Input(entry.operationId(), entry.transactionId(),
                            BigDecimal.valueOf(entry.amount(), 2), entry.currency(), entry.type()))
                    .toList();
            file = files.saveAndFlush(new CompensationFile(request.fileId(), request.businessDate(), entries, Instant.now()));
            audit.record(Actor.SWITCH, null, AuditAction.FILE_IMPORTED, Resource.COMPENSATION_FILE,
                    file.getId(), AuditOutcome.SUCCESS, null);
        }
        keys.insert(key, file.getId(), hash);
        return receipt(file.getFileId());
    }

    private static FileReceipt receipt(String fileId) {
        return new FileReceipt(fileId, CompensationFileStatus.RECEIVED);
    }

    private static boolean isConcurrentImport(DataIntegrityViolationException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.sql.SQLException sql && "23505".equals(sql.getSQLState())) {
                String message = String.valueOf(sql.getMessage()).toLowerCase(Locale.ROOT);
                return message.contains("uk_compensation_file_id") || message.contains("pk_compensation_import_keys")
                        || message.contains("primary key on public.compensation_import_keys");
            }
        }
        return false;
    }

    public static final class Conflict extends RuntimeException {}
}
