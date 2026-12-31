package ma.cartati.reconciliation.reconciliation.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import ma.cartati.reconciliation.compensation.enums.CompensationFileStatus;
import ma.cartati.reconciliation.compensation.repository.CompensationFileRepository;
import ma.cartati.reconciliation.reconciliation.dto.BatchResponse;
import ma.cartati.reconciliation.reconciliation.entity.ReconciliationBatch;
import ma.cartati.reconciliation.reconciliation.enums.ReconciliationBatchStatus;
import ma.cartati.reconciliation.reconciliation.repository.BatchLaunchKeyRepository;
import ma.cartati.reconciliation.reconciliation.repository.ReconciliationBatchRepository;
import ma.cartati.reconciliation.reconciliation.service.BatchRejected.Code;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ReconciliationBatchService {
    private static final Logger LOG = LoggerFactory.getLogger(ReconciliationBatchService.class);
    private static final List<ReconciliationBatchStatus> ACTIVE =
            List.of(ReconciliationBatchStatus.PENDING, ReconciliationBatchStatus.RUNNING);
    private final CompensationFileRepository files;
    private final ReconciliationBatchRepository batches;
    private final BatchLaunchKeyRepository keys;
    private final ObjectProvider<ReconciliationBatchEngine> engines;
    private final Executor executor;
    private final TransactionTemplate tx;

    public ReconciliationBatchService(CompensationFileRepository files, ReconciliationBatchRepository batches,
            BatchLaunchKeyRepository keys, ObjectProvider<ReconciliationBatchEngine> engines,
            @Qualifier("reconciliationBatchExecutor") Executor executor, PlatformTransactionManager transactions) {
        this.files = files;
        this.batches = batches;
        this.keys = keys;
        this.engines = engines;
        this.executor = executor;
        tx = new TransactionTemplate(transactions);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Transactional(propagation = Propagation.NEVER)
    public BatchResponse launch(UUID admin, String key, String fileId) {
        String hash = keyHash(key);
        Admission admission;
        try {
            admission = tx.execute(status -> admit(admin, hash, fileId));
        } catch (DataIntegrityViolationException failure) {
            if (!admissionCollision(failure)) {
                throw failure;
            }
            // The failed transaction is rolled back before reading the winning admission.
            admission = tx.execute(status -> admit(admin, hash, fileId));
        }
        if (admission.engine() != null) {
            UUID id = admission.response().batchId();
            var engine = admission.engine();
            try {
                executor.execute(() -> run(id, engine));
            } catch (RejectedExecutionException failure) {
                start(id);
                finish(id, false);
                throw new BatchRejected(Code.RECONCILIATION_ENGINE_UNAVAILABLE);
            }
        }
        return admission.response();
    }

    @Transactional(readOnly = true)
    public BatchResponse status(UUID id) {
        return view(find(id));
    }

    private Admission admit(UUID admin, String hash, String fileId) {
        var prior = replay(admin, hash, fileId);
        if (prior != null) {
            return prior;
        }
        var file = files.findByFileIdForUpdate(fileId)
                .orElseThrow(() -> new BatchRejected(Code.COMPENSATION_FILE_NOT_FOUND));
        prior = replay(admin, hash, fileId);
        if (prior != null) {
            return prior;
        }
        if (file.getStatus() != CompensationFileStatus.VALIDATED) {
            throw new BatchRejected(Code.COMPENSATION_FILE_NOT_VALIDATED);
        }
        if (batches.existsByFile_IdAndStatusIn(file.getId(), ACTIVE)) {
            throw new BatchRejected(Code.ACTIVE_BATCH_EXISTS);
        }
        var engine = engines.getIfUnique();
        if (engine == null) {
            throw new BatchRejected(Code.RECONCILIATION_ENGINE_UNAVAILABLE);
        }
        var batch = batches.saveAndFlush(new ReconciliationBatch(file, Instant.now()));
        keys.insert(admin, hash, batch.getId());
        return new Admission(view(batch), engine);
    }

    private Admission replay(UUID admin, String hash, String fileId) {
        var prior = keys.find(admin, hash);
        if (prior.isEmpty()) {
            return null;
        }
        var response = view(find(prior.get()));
        if (!response.fileId().equals(fileId)) {
            throw new BatchRejected(Code.IDEMPOTENCY_CONFLICT);
        }
        return new Admission(response, null);
    }

    private void run(UUID id, ReconciliationBatchEngine engine) {
        try {
            var execution = start(id);
            boolean completed = false;
            try {
                engine.execute(execution);
                completed = true;
            } catch (RuntimeException failure) {
                LOG.warn("Reconciliation engine failed for batch {}", id);
            } finally {
                finish(id, completed);
            }
        } catch (RuntimeException failure) {
            LOG.error("Unable to persist reconciliation batch state for {}", id);
        }
    }

    private ReconciliationBatchEngine.Execution start(UUID id) {
        return tx.execute(status -> {
            var batch = find(id);
            batch.start(Instant.now());
            var file = batch.getFile();
            return new ReconciliationBatchEngine.Execution(id, file.getId(), file.getFileId(), file.getBusinessDate());
        });
    }

    private void finish(UUID id, boolean completed) {
        tx.executeWithoutResult(status -> {
            var batch = find(id);
            if (completed) {
                batch.complete(Instant.now());
            } else {
                batch.fail(Instant.now());
            }
        });
    }

    private ReconciliationBatch find(UUID id) {
        return batches.findById(id).orElseThrow(() -> new BatchRejected(Code.BATCH_NOT_FOUND));
    }

    private static BatchResponse view(ReconciliationBatch batch) {
        return new BatchResponse(batch.getId(), batch.getFile().getFileId(), batch.getStatus());
    }

    private static String keyHash(String key) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(("CARTATI/RECONCILIATION/BATCH/KEY/1\n" + key).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Batch key fingerprint unavailable");
        }
    }

    private static boolean admissionCollision(DataIntegrityViolationException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.sql.SQLException sql && "23505".equals(sql.getSQLState())) {
                var message = String.valueOf(sql.getMessage()).toLowerCase(Locale.ROOT);
                return message.contains("pk_reconciliation_batch_launch_keys")
                        || message.contains("uk_reconciliation_active_batch")
                        || message.contains("primary key on public.reconciliation_batch_launch_keys");
            }
        }
        return false;
    }

    private record Admission(BatchResponse response, ReconciliationBatchEngine engine) {}
}
