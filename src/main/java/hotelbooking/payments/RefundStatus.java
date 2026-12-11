package hotelbooking.payments;

public enum RefundStatus {
    REFUNDED,
    /** Refused because the card is closed; retrying will not change the answer. */
    REFUSED,
    UNAVAILABLE
}
