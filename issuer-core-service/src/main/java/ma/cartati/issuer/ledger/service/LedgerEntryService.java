package ma.cartati.issuer.ledger.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import ma.cartati.issuer.common.UniqueConstraint;
import ma.cartati.issuer.funding.entity.FundingSource;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import ma.cartati.issuer.ledger.entity.LedgerEntry;
import ma.cartati.issuer.card.entity.PrepaidBalance;
import ma.cartati.issuer.ledger.enums.LedgerEntryType;
import ma.cartati.issuer.ledger.repository.LedgerEntryRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class LedgerEntryService {
    private final FundingSourceRepository fundingSources;
    private final LedgerEntryRepository entries;

    public LedgerEntryService(FundingSourceRepository fundingSources, LedgerEntryRepository entries) {
        this.fundingSources = fundingSources;
        this.entries = entries;
    }

    /** The caller must acquire the source lock before loading it, and own the transaction of the movement. */
    public LedgerEntry record(FundingSource lockedSource, String operationId, String transactionId,
                              BigDecimal amount, LedgerEntryType type, UUID originalEntryId, Instant createdAt) {
        if (!fundingSources.isLockedForUpdate(lockedSource)) {
            throw new IllegalStateException("Ledger writes require the current funding source lock");
        }
        if (type == LedgerEntryType.CLOSURE && !(lockedSource instanceof PrepaidBalance)) {
            throw new IllegalArgumentException("Closure restitution requires a prepaid balance");
        }
        var direction = type.direction();
        var entry = new LedgerEntry(lockedSource.getId(), operationId, transactionId, amount,
                lockedSource.getCurrency().getCurrencyCode(), direction, type, originalEntryId, createdAt);
        if (type == LedgerEntryType.CAPTURE && entries.hasCapture(entry.getFundingSourceId(), entry.getTransactionId())) {
            throw new IllegalStateException("Transaction already captured on this funding source");
        }
        if (type == LedgerEntryType.REFUND) {
            validateRefund(entry);
        }
        try {
            entries.insert(entry);
        } catch (RuntimeException failure) {
            if (UniqueConstraint.LEDGER_OPERATION.matches(failure)) {
                throw new DuplicateLedgerOperationException();
            }
            throw failure;
        }
        return entry;
    }

    private void validateRefund(LedgerEntry refund) {
        var capture = entries.findById(refund.getOriginalEntryId())
                .orElseThrow(() -> new IllegalArgumentException("Original capture not found"));
        if (capture.getType() != LedgerEntryType.CAPTURE
                || !capture.getFundingSourceId().equals(refund.getFundingSourceId())
                || !capture.getCurrency().equals(refund.getCurrency())
                || !capture.getTransactionId().equals(refund.getTransactionId())) {
            throw new IllegalArgumentException("Refund does not match original capture");
        }
        if (entries.refundedAmount(capture.getId()).add(refund.getAmount()).compareTo(capture.getAmount()) > 0) {
            throw new IllegalStateException("Refund exceeds captured amount");
        }
    }

    public static final class DuplicateLedgerOperationException extends IllegalStateException {
        private DuplicateLedgerOperationException() {
            super("Ledger operation already recorded");
        }
    }
}
