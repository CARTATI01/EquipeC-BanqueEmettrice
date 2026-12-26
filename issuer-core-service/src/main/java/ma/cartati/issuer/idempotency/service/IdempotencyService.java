package ma.cartati.issuer.idempotency.service;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import ma.cartati.issuer.common.UniqueConstraint;
import ma.cartati.issuer.idempotency.entity.IdempotencyRecord;
import ma.cartati.issuer.idempotency.repository.IdempotencyRecordRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class IdempotencyService {

    private final IdempotencyRecordRepository repository;
    private final TransactionTemplate transaction;
    private final TransactionTemplate readCommitted;
    private final TransactionTemplate lookup;

    public IdempotencyService(IdempotencyRecordRepository repository, PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.transaction = new TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.readCommitted = new TransactionTemplate(transactionManager);
        readCommitted.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.lookup = new TransactionTemplate(transactionManager);
        lookup.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        lookup.setReadOnly(true);
    }

    /**
     * The caller supplies a deterministic, non-sensitive representation and a snapshot
     * containing only the fields approved for replay. The operation must join this transaction.
     */
    public Response execute(Request request, Supplier<Response> operation) {
        return execute(transaction, request, operation);
    }

    public Response executeReadCommitted(Request request, Supplier<Response> operation) {
        return execute(readCommitted, request, operation);
    }

    private Response execute(TransactionTemplate writes, Request request, Supplier<Response> operation) {
        String hash = hash(request.canonicalRequest());
        try {
            return writes.execute(status -> executeOnce(request, hash, operation));
        } catch (DataIntegrityViolationException failure) {
            if (!UniqueConstraint.IDEMPOTENCY_SCOPE.matches(failure)) {
                throw failure;
            }
            return replay(request).orElseThrow(() -> failure);
        }
    }

    /**
     * Joins a PostgreSQL READ COMMITTED attempt. Serialize before the first read so a
     * concurrent replay never runs the operation, including non-transactional preparation.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Response executeSerializedInCurrentTransaction(Request request, Supplier<Response> operation) {
        repository.lockScope(scopeLock(request));
        return executeOnce(request, hash(request.canonicalRequest()), operation);
    }

    private Response executeOnce(Request request, String hash, Supplier<Response> operation) {
        return find(request, hash).orElseGet(() -> {
            Response response = operation.get();
            repository.saveAndFlush(new IdempotencyRecord(
                    request.actorId(), request.operationType(), request.resourceKey(), request.key(),
                    hash, response.status(), response.snapshot(), request.createdAt()));
            return response;
        });
    }

    private static long scopeLock(Request request) {
        var digest = sha256();
        for (String part : new String[]{"cartati/idempotency/scope/v1", request.actorId(), request.operationType(),
                request.resourceKey(), request.key()}) {
            byte[] encoded = part.getBytes(StandardCharsets.UTF_8);
            digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(encoded.length).array());
            digest.update(encoded);
        }
        return ByteBuffer.wrap(digest.digest()).getLong();
    }

    /** Called after a competing business transaction has rolled back. */
    public Optional<Response> replay(Request request) {
        return lookup.execute(status -> find(request, hash(request.canonicalRequest())));
    }

    private Optional<Response> find(Request request, String hash) {
        return repository.findByActorIdAndOperationTypeAndResourceKeyAndIdempotencyKey(
                request.actorId(), request.operationType(), request.resourceKey(), request.key())
                .map(record -> {
                    if (!record.getRequestHash().equals(hash)) {
                        throw new IdempotencyConflictException();
                    }
                    return new Response(record.getResponseStatus(), record.getResponseSnapshot());
                });
    }

    private static String hash(String canonicalRequest) {
        return HexFormat.of().formatHex(sha256().digest(canonicalRequest.getBytes(StandardCharsets.UTF_8)));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Required SHA-256 algorithm is unavailable", failure);
        }
    }

    public record Request(String actorId, String operationType, String resourceKey, String key,
                          String canonicalRequest, Instant createdAt) {
        public Request {
            Objects.requireNonNull(actorId, "actorId");
            Objects.requireNonNull(operationType, "operationType");
            Objects.requireNonNull(resourceKey, "resourceKey");
            Objects.requireNonNull(canonicalRequest, "canonicalRequest");
            Objects.requireNonNull(createdAt, "createdAt");
            if (key == null || key.length() < 16 || key.length() > 128) {
                throw new IllegalArgumentException("Idempotency-Key must contain 16 to 128 characters");
            }
        }

        @Override
        public String toString() {
            return "IdempotencyRequest[redacted]";
        }
    }

    public record Response(int status, String snapshot) {
        public Response {
            if (status < 200 || status >= 300) {
                throw new IllegalArgumentException("Only successful responses can be recorded");
            }
            Objects.requireNonNull(snapshot, "snapshot");
        }

        @Override
        public String toString() {
            return "IdempotencyResponse[redacted]";
        }
    }

    public static final class IdempotencyConflictException extends RuntimeException {
        public IdempotencyConflictException() {
            super("IDEMPOTENCY_CONFLICT");
        }
    }
}
