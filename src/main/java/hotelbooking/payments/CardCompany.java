package hotelbooking.payments;

import java.math.BigDecimal;

/**
 * P12c: payments' public contract, an external card company that commits each charge/refund at once and
 * never holds a transaction for the hotel, so no two-phase commit: the booking is a saga. A request id it has
 * seen is answered from its own record and never acted on twice, so every call is safe to retry.
 */
public interface CardCompany {
    /** Takes the amount from the guest's card. A decline takes nothing and is kept under this request id. */
    ChargeStatus charge(String requestId, String reservationId, String guestEmail, BigDecimal amount);

    /**
     * Returns what chargeRequest took. A charge never received is voided so it can never be taken later;
     * that also answers Refunded, as nothing is owed.
     */
    RefundStatus refund(String requestId, String chargeRequest, String reservationId, String guestEmail, BigDecimal amount);
}
