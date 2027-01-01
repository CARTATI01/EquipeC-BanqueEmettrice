package ma.cartati.issuer.ledger.service;

import java.time.Instant;
import java.time.LocalDate;

/** To be supplied after C-AD-06 is agreed. No implicit calendar day or server timezone. */
@FunctionalInterface
public interface LedgerBusinessDay {
    Window resolve(LocalDate businessDate);

    record Window(Instant startInclusive, Instant endExclusive) {
        public Window {
            if (!startInclusive.isBefore(endExclusive)) throw new IllegalArgumentException("Invalid ledger window");
        }
    }
}
