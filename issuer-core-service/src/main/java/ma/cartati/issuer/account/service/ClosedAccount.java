package ma.cartati.issuer.account.service;

import java.time.Instant;
import java.util.UUID;

public record ClosedAccount(AccountView account, UUID closedBy, Instant closedAt) {
}
