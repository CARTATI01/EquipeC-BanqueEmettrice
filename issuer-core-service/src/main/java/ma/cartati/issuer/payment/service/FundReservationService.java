package ma.cartati.issuer.payment.service;

import java.time.Clock;
import ma.cartati.issuer.funding.repository.FundingSourceRepository;
import ma.cartati.issuer.limit.enums.LimitPeriod;
import ma.cartati.issuer.limit.repository.LimitUsageRepository;
import ma.cartati.issuer.payment.enums.PaymentDecisionReason;
import ma.cartati.issuer.payment.enums.PaymentStatus;
import ma.cartati.issuer.payment.enums.ReservationStatus;
import ma.cartati.issuer.payment.repository.FundReservationRepository;
import ma.cartati.issuer.payment.repository.PaymentTransactionRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FundReservationService {
    private final PaymentTransactionRepository payments;
    private final FundReservationRepository reservations;
    private final FundingSourceRepository sources;
    private final LimitUsageRepository usages;
    private final Clock clock;

    public FundReservationService(PaymentTransactionRepository payments, FundReservationRepository reservations,
            FundingSourceRepository sources, LimitUsageRepository usages, @Qualifier("bankAccountClock") Clock clock) {
        this.payments = payments;
        this.reservations = reservations;
        this.sources = sources;
        this.usages = usages;
        this.clock = clock;
    }

    /** Only handles existing holds. The caller handles early reversals and the Switch response. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void releaseForCancellation(String transactionId, PaymentDecisionReason reason,
                                       PaymentAuthorizationService.BusinessCalendar calendar) {
        payments.lockTransactionId(transactionId);
        var payment = payments.findByTransactionId(transactionId).orElseThrow();
        var source = sources.findByIdForUpdate(payment.getFundingSourceId()).orElseThrow();
        var hold = reservations.findByPaymentTransactionId(payment.getId())
                .orElseThrow(() -> new IllegalStateException("Payment has no reservation"));
        if (!payment.getFundingSourceId().equals(hold.getFundingSourceId())
                || payment.getAmount().compareTo(hold.getAmount()) != 0) {
            throw new IllegalStateException("Reservation does not match payment");
        }
        if (payment.getStatus() == PaymentStatus.ANNULEE && hold.getStatus() == ReservationStatus.RELEASED) {
            return;
        }
        if (!payment.isAuthorized() || hold.getStatus() != ReservationStatus.ACTIVE) {
            throw new IllegalStateException("Payment has no matching active reservation");
        }
        var now = clock.instant();
        payment.markCancelled(reason, now);
        source.release(hold.getAmount());
        for (var period : LimitPeriod.values()) {
            // A cancellation can arrive after the daily or monthly boundary.
            var start = calendar.window(period, payment.getAuthorizedAt()).start();
            usages.findByCardIdAndPeriodTypeAndPeriodStart(payment.getCardId(), period, start)
                    .orElseThrow(() -> new IllegalStateException("Missing reserved limit usage"))
                    .release(hold.getAmount(), now);
        }
        hold.settle(payment);
    }
}
