package ma.cartati.reconciliation.discrepancy.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import ma.cartati.reconciliation.audit.repository.ReconciliationAuditRepository;
import ma.cartati.reconciliation.audit.service.ReconciliationAuditWriter;
import ma.cartati.reconciliation.discrepancy.enums.DiscrepancyStatus;
import org.springframework.dao.DuplicateKeyException;
import java.util.UUID;
import ma.cartati.reconciliation.discrepancy.dto.DiscrepancyResponse;
import ma.cartati.reconciliation.discrepancy.mapper.DiscrepancyMapper;
import ma.cartati.reconciliation.discrepancy.repository.DiscrepancyRepository;
import ma.cartati.reconciliation.reconciliation.repository.ReconciliationBatchRepository;
import ma.cartati.reconciliation.reconciliation.service.BatchRejected;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DiscrepancyService {
    private final DiscrepancyRepository discrepancies;
    private final ReconciliationBatchRepository batches;

    private final ReconciliationAuditRepository history;
    private final ReconciliationAuditWriter audit;

    public DiscrepancyService(DiscrepancyRepository discrepancies, ReconciliationBatchRepository batches,
                              ReconciliationAuditRepository history, ReconciliationAuditWriter audit) {
        this.discrepancies = discrepancies;
        this.batches = batches;
        this.history = history;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<DiscrepancyResponse> list(UUID batchId) {
        batches.findById(batchId).orElseThrow(() -> new BatchRejected(BatchRejected.Code.BATCH_NOT_FOUND));
        return discrepancies.findAllByResult_Batch_IdOrderByIdAsc(batchId).stream()
                .map(DiscrepancyMapper::response).toList();
    }

    public static final class Missing extends RuntimeException {}
    public static final class Conflict extends RuntimeException {}

    @Transactional
    public DiscrepancyResponse resolve(UUID id, UUID admin, String key, String comment) {
        if (admin == null || comment == null || comment.isBlank() || key == null
                || key.isBlank() || !key.matches("[^,\\p{Cntrl}]{16,128}")) {
            throw new IllegalArgumentException("Invalid resolution");
        }
        var discrepancy = discrepancies.findLockedById(id).orElseThrow(Missing::new);
        String keyHash = fingerprint("key", key);
        String requestHash = fingerprint("request", id + "\n" + comment);
        if (discrepancy.getStatus() == DiscrepancyStatus.RESOLVED
                && history.isResolutionReplay(id, admin, keyHash, requestHash)) {
            return DiscrepancyMapper.response(discrepancy);
        }
        if (discrepancy.getStatus() != DiscrepancyStatus.DETECTED) throw new Conflict();
        try {
            audit.recordResolution(id, admin, Instant.now(), comment, keyHash, requestHash);
        } catch (DuplicateKeyException duplicate) {
            throw new Conflict();
        }
        discrepancy.resolve();
        return DiscrepancyMapper.response(discrepancy);
    }

    private static String fingerprint(String purpose, String value) {
        try {
            byte[] bytes = ("CARTATI/resolution/v1/" + purpose + "\n" + value).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }
}
