package ma.cartati.issuer.funding.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Inheritance;
import jakarta.persistence.InheritanceType;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Objects;
import java.util.UUID;
import ma.cartati.issuer.funding.enums.FundingSourceStatus;

@Entity
@Table(name = "funding_sources")
@Inheritance(strategy = InheritanceType.JOINED)
public abstract class FundingSource {

    private static final Currency MAD = Currency.getInstance("MAD");
    private static final BigDecimal ZERO = BigDecimal.valueOf(0, 2);
    private static final BigDecimal MAX_AMOUNT = BigDecimal.valueOf(Long.MAX_VALUE, 2);

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "holder_id", nullable = false, updatable = false)
    private UUID holderId;

    @Column(name = "booked_balance", nullable = false, precision = 19, scale = 2)
    private BigDecimal bookedBalance = ZERO;

    @Column(name = "reserved_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal reservedAmount = ZERO;

    @Column(nullable = false, length = 3, updatable = false)
    private Currency currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 7)
    private FundingSourceStatus status = FundingSourceStatus.ACTIVE;

    @Version
    @Column(nullable = false)
    private Long version;

    protected FundingSource() {
    }

    protected FundingSource(UUID holderId, Currency currency) {
        this.holderId = Objects.requireNonNull(holderId, "holderId");
        if (!MAD.equals(currency)) {
            throw new IllegalArgumentException("Funding source currency must be MAD");
        }
        this.currency = currency;
    }

    public BigDecimal getAvailableBalance() {
        return bookedBalance.subtract(reservedAmount);
    }

    public boolean isActive() {
        return status == FundingSourceStatus.ACTIVE;
    }

    public void credit(BigDecimal amount) {
        requireStatus(FundingSourceStatus.ACTIVE);
        BigDecimal newBalance = bookedBalance.add(positiveAmount(amount));
        if (newBalance.compareTo(MAX_AMOUNT) > 0) {
            throw new IllegalStateException("Credit exceeds maximum booked balance");
        }
        bookedBalance = newBalance;
    }

    public void reserve(BigDecimal amount) {
        requireStatus(FundingSourceStatus.ACTIVE);
        BigDecimal reservation = positiveAmount(amount);
        if (reservation.compareTo(getAvailableBalance()) > 0) {
            throw new IllegalStateException("Insufficient available balance");
        }
        reservedAmount = reservedAmount.add(reservation);
    }

    public void capture(BigDecimal amount) {
        BigDecimal capture = reservedOperationAmount(amount);
        bookedBalance = bookedBalance.subtract(capture);
        reservedAmount = reservedAmount.subtract(capture);
    }

    public void release(BigDecimal amount) {
        reservedAmount = reservedAmount.subtract(reservedOperationAmount(amount));
    }

    public void block() {
        requireStatus(FundingSourceStatus.ACTIVE);
        status = FundingSourceStatus.BLOCKED;
    }

    public void unblock() {
        requireStatus(FundingSourceStatus.BLOCKED);
        status = FundingSourceStatus.ACTIVE;
    }

    public void close() {
        requireStatus(FundingSourceStatus.ACTIVE);
        if (bookedBalance.signum() != 0 || reservedAmount.signum() != 0) {
            throw new IllegalStateException("Closing requires zero balances");
        }
        status = FundingSourceStatus.CLOSED;
    }

    protected final BigDecimal settleAndClose() {
        requireStatus(FundingSourceStatus.ACTIVE);
        if (reservedAmount.signum() != 0) {
            throw new IllegalStateException("Settlement requires zero reservations");
        }
        BigDecimal amount = bookedBalance;
        bookedBalance = BigDecimal.ZERO.setScale(2);
        status = FundingSourceStatus.CLOSED;
        return amount;
    }

    private static BigDecimal positiveAmount(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0 || amount.compareTo(MAX_AMOUNT) > 0) {
            throw new IllegalArgumentException("Amount must be positive and fit in int64 cents");
        }
        try {
            return amount.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException failure) {
            throw new IllegalArgumentException("Amount must be representable in whole cents", failure);
        }
    }

    private BigDecimal reservedOperationAmount(BigDecimal amount) {
        if (status == FundingSourceStatus.CLOSED) {
            throw new IllegalStateException("Funding source is closed");
        }
        BigDecimal operationAmount = positiveAmount(amount);
        if (operationAmount.compareTo(reservedAmount) > 0) {
            throw new IllegalStateException("Insufficient reserved amount");
        }
        return operationAmount;
    }

    private void requireStatus(FundingSourceStatus required) {
        if (status != required) {
            throw new IllegalStateException("Operation requires funding source status " + required);
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getHolderId() {
        return holderId;
    }

    public BigDecimal getBookedBalance() {
        return bookedBalance;
    }

    public BigDecimal getReservedAmount() {
        return reservedAmount;
    }

    public Currency getCurrency() {
        return currency;
    }

    public FundingSourceStatus getStatus() {
        return status;
    }

    public Long getVersion() {
        return version;
    }
}
