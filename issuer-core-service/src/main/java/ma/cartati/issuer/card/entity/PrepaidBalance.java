package ma.cartati.issuer.card.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.UUID;
import ma.cartati.issuer.funding.entity.FundingSource;

@Entity
@Table(name = "prepaid_balances")
public class PrepaidBalance extends FundingSource {
    public BigDecimal settleForClosure() {
        return settleAndClose();
    }
    protected PrepaidBalance() {
    }

    public PrepaidBalance(UUID holderId) {
        super(holderId, Currency.getInstance("MAD"));
    }
}
