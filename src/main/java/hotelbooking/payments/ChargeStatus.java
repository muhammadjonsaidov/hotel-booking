package hotelbooking.payments;

public enum ChargeStatus {
    CHARGED,
    DECLINED,
    /** The card company did not answer: the outcome is unknown. */
    UNAVAILABLE
}
