package ma.cartati.reconciliation.compensation.service;

public final class InvalidCompensationIntegrity extends RuntimeException {
    public InvalidCompensationIntegrity() {
        super("Compensation integrity verification failed");
    }
}
