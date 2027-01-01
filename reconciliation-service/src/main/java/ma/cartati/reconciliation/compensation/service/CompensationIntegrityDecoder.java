package ma.cartati.reconciliation.compensation.service;

import java.math.BigInteger;
import java.util.Map;
import ma.cartati.reconciliation.compensation.dto.CompensationImportRequest;

/** Implement only after the B-C wire format is approved. */
public interface CompensationIntegrityDecoder {
    /**
     * Decode one envelope. The content must be bound to both checked byte sequences and the declared
     * line count and per-currency totals must be bound to the signed sequence.
     * Reject malformed envelopes as InvalidCompensationIntegrity before returning evidence.
     */
    Evidence decode(byte[] envelope);

    record Totals(BigInteger captures, BigInteger refunds) {
        public BigInteger net() {
            return captures.subtract(refunds);
        }
    }

    record Evidence(CompensationImportRequest content, byte[] checksumInput, byte[] checksum,
            byte[] signatureInput, byte[] signature, long lineCount, Map<String, Totals> totals) {
        @Override
        public String toString() { return "CompensationIntegrityEvidence[redacted]"; }
    }
}
