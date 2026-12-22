package ma.cartati.issuer.account.service;

import java.util.UUID;
import ma.cartati.issuer.funding.enums.FundingSourceStatus;

public record AccountStatusChange(UUID accountId, FundingSourceStatus status) {
}
