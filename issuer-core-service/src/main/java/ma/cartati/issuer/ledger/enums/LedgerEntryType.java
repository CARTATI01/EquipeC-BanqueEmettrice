package ma.cartati.issuer.ledger.enums;

public enum LedgerEntryType {
    DEPOSIT,
    RECHARGE,
    CAPTURE,
    REFUND,
    CLOSURE;

    public LedgerDirection direction() {
        return this == CAPTURE || this == CLOSURE ? LedgerDirection.DEBIT : LedgerDirection.CREDIT;
    }
}
