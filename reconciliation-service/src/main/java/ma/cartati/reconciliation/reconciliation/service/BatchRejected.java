package ma.cartati.reconciliation.reconciliation.service;

public final class BatchRejected extends RuntimeException {
    public enum Code { COMPENSATION_FILE_NOT_FOUND, BATCH_NOT_FOUND, COMPENSATION_FILE_NOT_VALIDATED,
        ACTIVE_BATCH_EXISTS, IDEMPOTENCY_CONFLICT, RECONCILIATION_ENGINE_UNAVAILABLE }

    private final Code code;

    public BatchRejected(Code code) { this.code = code; }
    public Code code() { return code; }
}
